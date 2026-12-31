#include "cohere.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstring>
#include <limits>
#include <map>
#include <thread>
#include <unordered_map>

#include "backends.h"
#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml.h"
#include "gguf.h"
#include "log.h"
#include "mel.h"

namespace mneme {

namespace {

constexpr const char * kArchitecture = "cohere_v2";
constexpr const char * kWordStart = "\xE2\x96\x81";  // "▁", the space of the tokenizer
constexpr float kNever = -std::numeric_limits<float>::infinity();
constexpr float kStrange = 0.75f;                    // a word that no dictionary has must be heard more clearly to be believed
constexpr int64_t kTornMs = 1000;                    // nobody waits so long in the middle of a word

// --- small helpers ------------------------------------------------------------

// Whether these are all numbers. One that is none spoils everything that is computed from it,
// and the search would then write nothing at all, as if nobody had spoken. The bits are looked
// at, so that no compiler setting can take it for granted that such a thing does not happen.
bool all_numbers(const float * values, size_t count) {
    constexpr uint32_t kExponent = 0x7F800000;
    uint32_t largest = 0;
    for (size_t i = 0; i < count; ++i) {
        uint32_t bits;
        std::memcpy(&bits, values + i, sizeof(bits));
        largest = std::max(largest, bits & kExponent);
    }
    return largest != kExponent;
}

// Takes out what was computed for a tensor, and says whether these are all numbers.
//
// The result of the last multiplication alone does not show that. Before ggml multiplies with
// a packed matrix it packs what it is given, and on the processors of phones that packing
// makes zeros of what is no number: what comes out are numbers again, all alike. So whoever
// asks looks at what goes into that multiplication as well.
bool numbers_of(ggml_tensor * tensor, std::vector<float> & values) {
    values.resize((size_t) ggml_nelements(tensor));
    ggml_backend_tensor_get(tensor, values.data(), 0, values.size() * sizeof(float));
    return all_numbers(values.data(), values.size());
}

struct FreeGguf {
    void operator()(gguf_context * g) const { gguf_free(g); }
};
struct FreeContext {
    void operator()(ggml_context * c) const { ggml_free(c); }
};
struct FreeBuffer {
    void operator()(ggml_backend_buffer_t b) const { ggml_backend_buffer_free(b); }
};
struct FreeBackend {
    void operator()(ggml_backend_t b) const { ggml_backend_free(b); }
};
struct FreeAllocator {
    void operator()(ggml_gallocr_t a) const { ggml_gallocr_free(a); }
};
using GgufPtr = std::unique_ptr<gguf_context, FreeGguf>;
using ContextPtr = std::unique_ptr<ggml_context, FreeContext>;
using BufferPtr = std::unique_ptr<ggml_backend_buffer, FreeBuffer>;
using BackendPtr = std::unique_ptr<ggml_backend, FreeBackend>;
using AllocatorPtr = std::unique_ptr<ggml_gallocr, FreeAllocator>;

// The model file, mapped into memory while its weights are copied out of it.
class Mapping {
public:
    ~Mapping() {
        if (data_) {
            munmap(data_, size_);
        }
    }
    bool open(const std::string & path) {
        const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) {
            return false;
        }
        struct stat st {};
        if (fstat(fd, &st) == 0 && st.st_size > 0) {
            void * p = mmap(nullptr, (size_t) st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
            if (p != MAP_FAILED) {
                data_ = p;
                size_ = (size_t) st.st_size;
            }
        }
        ::close(fd);
        return data_ != nullptr;
    }
    const uint8_t * at(size_t offset, size_t length) const {
        return offset <= size_ && length <= size_ - offset ? static_cast<const uint8_t *>(data_) + offset : nullptr;
    }
    void * data() const { return data_; }
    size_t size() const { return size_; }
    // The pages can be read from the file again if they are ever needed.
    void forget() const {
        if (data_) {
            madvise(data_, size_, MADV_DONTNEED);
        }
    }

private:
    void * data_ = nullptr;
    size_t size_ = 0;
};

// Reads the description at the start of the file and remembers what is missing.
class Header {
public:
    explicit Header(const gguf_context * g) : g_(g) {}

    int integer(const std::string & key) {
        const int64_t id = find(key);
        if (id < 0) {
            return 0;
        }
        switch (gguf_get_kv_type(g_, id)) {
            case GGUF_TYPE_UINT32: return (int) gguf_get_val_u32(g_, id);
            case GGUF_TYPE_INT32:  return (int) gguf_get_val_i32(g_, id);
            default:               return wrong(key), 0;
        }
    }
    float real(const std::string & key) {
        const int64_t id = find(key);
        if (id < 0) {
            return 0;
        }
        return gguf_get_kv_type(g_, id) == GGUF_TYPE_FLOAT32 ? gguf_get_val_f32(g_, id) : (wrong(key), 0.0f);
    }
    std::string text(const std::string & key) {
        const int64_t id = find(key);
        if (id < 0) {
            return "";
        }
        return gguf_get_kv_type(g_, id) == GGUF_TYPE_STRING ? gguf_get_val_str(g_, id) : (wrong(key), "");
    }
    std::vector<int32_t> integers(const std::string & key) {
        const int64_t id = find(key);
        if (id < 0) {
            return {};
        }
        if (gguf_get_kv_type(g_, id) != GGUF_TYPE_ARRAY || gguf_get_arr_type(g_, id) != GGUF_TYPE_INT32) {
            return wrong(key), std::vector<int32_t>();
        }
        const auto * data = static_cast<const int32_t *>(gguf_get_arr_data(g_, id));
        return std::vector<int32_t>(data, data + gguf_get_arr_n(g_, id));
    }
    std::vector<std::string> texts(const std::string & key) {
        const int64_t id = find(key);
        if (id < 0) {
            return {};
        }
        if (gguf_get_kv_type(g_, id) != GGUF_TYPE_ARRAY || gguf_get_arr_type(g_, id) != GGUF_TYPE_STRING) {
            return wrong(key), std::vector<std::string>();
        }
        std::vector<std::string> out(gguf_get_arr_n(g_, id));
        for (size_t i = 0; i < out.size(); ++i) {
            out[i] = gguf_get_arr_str(g_, id, i);
        }
        return out;
    }
    const std::string & problem() const { return problem_; }

private:
    int64_t find(const std::string & key) {
        const int64_t id = gguf_find_key(g_, key.c_str());
        if (id < 0) {
            wrong(key);
        }
        return id;
    }
    void wrong(const std::string & key) {
        if (problem_.empty()) {
            problem_ = key;
        }
    }

    const gguf_context * g_;
    std::string problem_;
};

struct Shape {
    int mels = 0;
    // encoder
    int enc_layers = 0, enc_width = 0, enc_heads = 0, enc_head = 0;
    float enc_eps = 0, enc_theta = 0, half_step = 0;
    int kernel = 0;
    float batch_eps = 0;
    // decoder
    int dec_layers = 0, dec_width = 0, dec_heads = 0, dec_kv_heads = 0, dec_head = 0;
    float dec_eps = 0, dec_theta = 0;
    int vocabulary = 0, longest = 0;
    int end = 0;
    std::vector<int32_t> prompt;
    std::vector<std::string> languages;
    std::vector<int32_t> language_ids;
    int any_language = 0, verbatim = 0;
    float seconds = 0;
    // word times
    int label_layer = 0, labels = 0, blank = 0;
    int edge_layer = 0, edge_width = 0;
    std::vector<int32_t> edge_dilations;
    float edge_eps = 0, edge_penalty = 0;
    int edge_window = 0, edge_shortest = 0, frames_per_step = 0;
};

struct EncoderBlock {
    struct Feed {
        ggml_tensor *norm, *gate, *gate_b, *up, *up_b, *down, *down_b;
    } feed1, feed2;
    ggml_tensor *norm_attn, *q, *k, *v, *out, *out_b, *q_norm, *k_norm;
    ggml_tensor *norm_conv, *point1, *point1_b, *depth, *depth_b, *scale, *shift, *point2, *point2_b;
};

struct DecoderBlock {
    ggml_tensor *norm_self, *q, *k, *v, *out, *q_norm, *k_norm;
    ggml_tensor *norm_cross, *cq, *ck, *cv, *cout, *cq_norm, *ck_norm;
    ggml_tensor *norm_feed, *gate, *up, *down;
};

struct EdgeBlock {
    ggml_tensor *norm, *norm_b, *conv, *conv_b, *point, *point_b;
};

struct Span32 {
    int begin;
    int end;
};

} // namespace

struct CohereModel::Impl {
    Mapping file;
    Shape shape;
    std::string name;
    const std::atomic<bool> * cancel = nullptr;

    // Order matters: what is declared last is destroyed first.
    BackendPtr backend;
    ThreadTeam team;
    std::vector<ContextPtr> contexts;
    std::vector<BufferPtr> buffers;
    std::map<std::string, ggml_tensor *> tensors;

    // subsampling
    ggml_tensor *sub0 = nullptr, *sub0_b = nullptr, *sub_out = nullptr, *sub_out_b = nullptr;
    ggml_tensor *sub_depth[2] = {}, *sub_depth_b[2] = {}, *sub_point[2] = {}, *sub_point_b[2] = {};
    std::vector<EncoderBlock> enc;
    ggml_tensor *enc_norm = nullptr, *bridge = nullptr;
    ggml_tensor *embed = nullptr, *head = nullptr, *dec_norm = nullptr;
    std::vector<DecoderBlock> dec;
    // word times
    const float * label_w = nullptr;  // stays in the file: only a few of its rows are needed
    std::vector<float> label_b;
    ggml_tensor *edge_in = nullptr, *edge_in_b = nullptr, *edge_step = nullptr, *edge_mel = nullptr, *edge_mel_b = nullptr;
    std::vector<EdgeBlock> edges;
    ggml_tensor *edge_out = nullptr, *edge_out_b = nullptr;

    MelFrontend mel;

    // tokenizer
    std::vector<std::string> tokens;      // as in the file
    std::vector<std::string> texts;       // with real spaces; empty for control tokens and single bytes
    std::vector<int> bytes;               // the byte that a token stands for, or -1
    std::vector<bool> control;
    std::vector<Lexicon::Letters> letters;
    std::vector<int32_t> labels;          // the label of a token in the head for word times, negative = none
    std::unordered_map<std::string, int32_t> ids;
    std::unordered_map<uint64_t, std::pair<int32_t, int32_t>> merges;  // two tokens -> rank, joined token

    // the last piece of sound
    AllocatorPtr enc_alloc, dec_alloc;
    std::vector<uint8_t> enc_memory, dec_memory;
    ContextPtr enc_context;
    std::vector<ggml_tensor *> cross_k, cross_v;
    ggml_tensor *enc_out = nullptr, *label_in = nullptr, *edge_logits = nullptr;
    int steps = 0;       // encoder frames of 80 ms
    int frames = 0;      // mel frames of 10 ms
    int64_t samples = 0;

    // what the decoder has written so far, one row for each token of each reading
    ContextPtr cache_context;
    BufferPtr cache_buffer;
    ggml_tensor *cache_k = nullptr, *cache_v = nullptr;
    int cache_rows = 0;

    std::string problem;  // what went wrong with the last piece

    bool stopped() const { return cancel && cancel->load(); }

    bool load(const std::string & path, int threads, bool light, std::string & error);
    bool read_header(const gguf_context * g, std::string & error);
    bool place_weights(const gguf_context * g, const ggml_context * meta, bool light, std::string & error);
    bool take_tensors(std::string & error);
    ggml_tensor * tensor(const std::string & tensor_name, std::string & missing);

    bool listen(const float * pcm, int64_t count);
    ggml_tensor * edge_head(ggml_context * c, ggml_tensor * mel_in, ggml_tensor * block);

    struct Cell {            // one token to be fed to the decoder
        int32_t token;
        int32_t position;
        std::vector<int32_t> rows;  // the rows of everything written before it, and its own
    };
    bool make_cache(int rows);
    bool step(const std::vector<Cell> & cells, int first_row, std::vector<float> & logits);
    bool read(const ReadOptions & options, std::vector<Reading> & out);

    std::string join(const int32_t * from, size_t count) const;
    void encode(const std::string & text, std::vector<int32_t> & out) const;
    bool words(const Reading & reading, const ReadOptions & options, std::vector<HeardWord> & out);
};

// --- loading --------------------------------------------------------------------

bool CohereModel::Impl::read_header(const gguf_context * g, std::string & error) {
    Header h(g);
    if (h.text("general.architecture") != kArchitecture) {
        error = "not a Cohere Transcribe 2 file";
        return false;
    }
    const std::string base = "stt.cohere_v2.";
    const std::string e = base + "encoder.";
    const std::string d = base + "decoder.";
    const std::string t = base + "ts.";
    Shape & s = shape;
    name = h.text("general.name");
    s.mels = h.integer(e + "num_mel_bins");
    s.enc_layers = h.integer(e + "n_layers");
    s.enc_width = h.integer(e + "d_model");
    s.enc_heads = h.integer(e + "n_heads");
    s.enc_head = h.integer(e + "head_dim");
    s.enc_eps = h.real(e + "rms_norm_eps");
    s.enc_theta = h.real(e + "rope_theta");
    s.half_step = h.real(e + "ffn_residual_scale");
    s.kernel = h.integer(e + "conv_kernel");
    s.batch_eps = h.real(e + "conv_bn_eps");
    s.dec_layers = h.integer(d + "n_layers");
    s.dec_width = h.integer(d + "d_model");
    s.dec_heads = h.integer(d + "n_heads");
    s.dec_kv_heads = h.integer(d + "n_kv_heads");
    s.dec_head = h.integer(d + "head_dim");
    s.dec_eps = h.real(d + "rms_norm_eps");
    s.dec_theta = h.real(d + "rope_theta");
    s.vocabulary = h.integer(d + "vocab_size");
    s.longest = h.integer(base + "generation.max_length");
    s.end = h.integer("tokenizer.ggml.eos_token_id");
    s.prompt = h.integers(base + "prompt.prefix_token_ids");
    s.languages = h.texts(base + "prompt.languages");
    s.language_ids = h.integers(base + "prompt.language_token_ids");
    s.any_language = h.integer(base + "prompt.auto_language_token_id");
    const std::vector<std::string> styles = h.texts(base + "prompt.transcript_styles");
    const std::vector<int32_t> style_ids = h.integers(base + "prompt.transcript_style_token_ids");
    s.seconds = h.real(base + "chunk.max_audio_clip_s");
    s.label_layer = h.integer(t + "ctc.layer");
    s.labels = h.integer(t + "ctc.n_classes");
    s.blank = h.integer(base + "ctc.blank_id");
    s.edge_layer = h.integer(t + "boundary.layer");
    s.edge_width = h.integer(t + "boundary.hidden_size");
    s.edge_dilations = h.integers(t + "boundary.dilations");
    s.edge_eps = h.real(t + "boundary.group_norm_eps");
    s.edge_penalty = h.real(t + "penalty");
    s.edge_window = h.integer(t + "window_frames");
    s.edge_shortest = h.integer(t + "min_duration_frames");
    s.frames_per_step = h.integer(t + "subsampling_factor");
    const int fft = h.integer("stt.frontend.n_fft");
    const int hop = h.integer("stt.frontend.hop_length");
    const int rate = h.integer("stt.frontend.sample_rate");
    tokens = h.texts("tokenizer.ggml.tokens");
    const std::vector<int32_t> types = h.integers("tokenizer.ggml.token_type");
    labels = h.integers(base + "ctc.token_to_label");
    const std::vector<std::string> rules = h.texts("tokenizer.ggml.merges");
    if (!h.problem().empty()) {
        error = "foreign: missing in the file: " + h.problem();
        return false;
    }
    const auto style = std::find(styles.begin(), styles.end(), "verbatim");
    if (s.enc_layers < 1 || s.enc_layers > 200 || s.dec_layers < 1 || s.dec_layers > 200 || s.enc_heads < 1 ||
        s.enc_head * s.enc_heads != s.enc_width || s.dec_heads < 1 || s.dec_kv_heads < 1 ||
        s.dec_heads % s.dec_kv_heads != 0 || s.dec_head < 2 || s.kernel % 2 == 0 || fft != MelFrontend::kFft ||
        hop != MelFrontend::kHop || rate != CohereModel::kRate || s.frames_per_step != 8 || s.vocabulary < 1 ||
        (int) tokens.size() != s.vocabulary || types.size() != tokens.size() || labels.size() != tokens.size() ||
        s.languages.size() != s.language_ids.size() || styles.size() != style_ids.size() || style == styles.end() ||
        s.label_layer >= s.enc_layers || s.edge_layer >= s.enc_layers || s.blank != s.labels - 1 ||
        s.longest < 64 || s.seconds < 5) {
        error = "foreign: this version of the model is not supported";
        return false;
    }
    s.verbatim = style_ids[(size_t) (style - styles.begin())];

    // The tokenizer.
    const size_t n = tokens.size();
    texts.resize(n);
    bytes.assign(n, -1);
    control.assign(n, false);
    letters.resize(n);
    for (size_t i = 0; i < n; ++i) {
        const std::string & token = tokens[i];
        ids.emplace(token, (int32_t) i);
        if (types[i] == 2 || types[i] == 3) {  // unknown, control
            control[i] = true;
            continue;
        }
        if (token.size() == 6 && token.compare(0, 3, "<0x") == 0 && token[5] == '>') {
            bytes[i] = (int) std::strtol(token.substr(3, 2).c_str(), nullptr, 16);
            continue;
        }
        std::string text;
        for (size_t k = 0; k < token.size();) {
            if (token.compare(k, 3, kWordStart) == 0) {
                text += ' ';
                k += 3;
            } else {
                text += token[k++];
            }
        }
        texts[i] = text;
        letters[i] = Lexicon::letters(text);
    }
    for (size_t r = 0; r < rules.size(); ++r) {
        const size_t space = rules[r].find(' ');
        if (space == std::string::npos) {
            continue;
        }
        const auto a = ids.find(rules[r].substr(0, space));
        const auto b = ids.find(rules[r].substr(space + 1));
        const auto joined = ids.find(rules[r].substr(0, space) + rules[r].substr(space + 1));
        if (a != ids.end() && b != ids.end() && joined != ids.end()) {
            merges[(uint64_t) a->second << 32 | (uint32_t) b->second] = {(int32_t) r, joined->second};
        }
    }
    return true;
}

namespace {

// Does this kind of memory hold the matrix in the order that the fast kernels
// of this CPU want (four or eight rows woven together)?
bool weaves(ggml_backend_buffer_type_t type, ggml_backend_dev_t dev, const ggml_tensor * weight) {
    ggml_init_params params{ggml_tensor_overhead() * 8, nullptr, true};
    ContextPtr context(ggml_init(params));
    BufferPtr empty(ggml_backend_buft_alloc_buffer(type, 0));
    if (!context || !empty) {
        return false;
    }
    ggml_tensor * w = ggml_dup_tensor(context.get(), weight);
    ggml_tensor * x = ggml_new_tensor_2d(context.get(), GGML_TYPE_F32, w->ne[0], 512);
    ggml_tensor * y = ggml_mul_mat(context.get(), w, x);
    w->buffer = empty.get();
    const bool ok = ggml_backend_dev_supports_op(dev, y);
    w->buffer = nullptr;
    return ok;
}

} // namespace

// Copies the weights into memory of our own, their rows woven together in the order that is
// fastest on this CPU. The light way copies nothing: they are used where they lie in the file.
// Their pages then belong to the file, so the phone can take them back when it needs the room,
// they do not count as memory of the app, and the plain kernels do the work.
bool CohereModel::Impl::place_weights(const gguf_context * g, const ggml_context * meta, bool light, std::string & error) {
    ggml_backend_dev_t dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    ggml_backend_buffer_type_t plain = ggml_backend_dev_buffer_type(dev);
    std::vector<ggml_backend_buffer_type_t> kinds;
    ggml_backend_buffer_t in_file = nullptr;
    if (light) {
        in_file = ggml_backend_cpu_buffer_from_ptr(file.data(), file.size());
        if (!in_file) {
            error = "memory: no room for the weights";
            return false;
        }
        ggml_backend_buffer_set_usage(in_file, GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
        buffers.emplace_back(in_file);
    } else if (auto extra = cpu_proc<ggml_backend_dev_get_extra_bufts_t>("ggml_backend_dev_get_extra_bufts")) {
        for (ggml_backend_buffer_type_t * b = extra(dev); b && *b; ++b) {
            kinds.push_back(*b);
        }
    }
    kinds.push_back(plain);

    const int64_t n = gguf_get_n_tensors(g);
    std::vector<ggml_context *> places(kinds.size(), nullptr);
    for (auto & place : places) {
        ggml_init_params params{ggml_tensor_overhead() * (size_t) (n + 2 * shape.enc_layers + 8), nullptr, true};
        place = ggml_init(params);
        contexts.emplace_back(place);
    }
    struct Copy {
        ggml_tensor * to;
        const uint8_t * from;
    };
    std::vector<Copy> copies;
    std::map<std::pair<int, int64_t>, size_t> kind_of;  // by type and number of rows
    const auto add = [&](const std::string & tensor_name, const ggml_tensor * like, const uint8_t * from, bool matrix) {
        size_t kind = kinds.size() - 1;
        if (matrix) {
            const auto key = std::make_pair((int) like->type, like->ne[1]);
            const auto it = kind_of.find(key);
            if (it != kind_of.end()) {
                kind = it->second;
            } else {
                for (size_t i = 0; i + 1 < kinds.size(); ++i) {
                    if (weaves(kinds[i], dev, like)) {
                        kind = i;
                        break;
                    }
                }
                kind_of[key] = kind;
            }
        }
        ggml_tensor * t = ggml_dup_tensor(places[kind], like);
        ggml_set_name(t, tensor_name.c_str());
        tensors[tensor_name] = t;
        if (in_file && from) {
            ggml_backend_tensor_alloc(in_file, t, const_cast<uint8_t *>(from));
        } else {
            copies.push_back({t, from});
        }
    };

    const size_t start = gguf_get_data_offset(g);
    std::map<std::string, const float *> kept;
    for (int64_t i = 0; i < n; ++i) {
        const std::string tensor_name = gguf_get_tensor_name(g, i);
        const ggml_tensor * like = ggml_get_tensor(const_cast<ggml_context *>(meta), tensor_name.c_str());
        const uint8_t * from = like ? file.at(start + gguf_get_tensor_offset(g, i), ggml_nbytes(like)) : nullptr;
        if (!from) {
            error = "cut: the file ends after " + std::to_string(file.size()) + " bytes, before " + tensor_name;
            return false;
        }
        const bool numbers = like->type == GGML_TYPE_F32;
        if (tensor_name.compare(0, 9, "frontend.") == 0 || tensor_name.compare(0, 7, "ts.ctc.") == 0 ||
            tensor_name.find(".conv.bn.") != std::string::npos) {
            if (!numbers) {
                error = "foreign: unexpected type of " + tensor_name;
                return false;
            }
            kept[tensor_name] = reinterpret_cast<const float *>(from);
            if (tensor_name.find(".conv.bn.weight") != std::string::npos) {
                // The normalisation of a finished network is one multiplication and one addition.
                const std::string block = tensor_name.substr(0, tensor_name.rfind('.'));
                add(block + ".scale", like, nullptr, false);
                add(block + ".shift", like, nullptr, false);
            }
            continue;
        }
        const bool matrix = ggml_is_quantized(like->type) && ggml_n_dims(like) == 2;
        if (tensor_name == "dec.embed.token.weight") {
            add(tensor_name, like, from, false);  // to look up tokens
            add("dec.head", like, from, matrix);  // to choose them
        } else {
            add(tensor_name, like, from, matrix);
        }
    }

    const auto need = [&](const std::string & tensor_name, int64_t count) -> const float * {
        const auto it = kept.find(tensor_name);
        const ggml_tensor * like = ggml_get_tensor(const_cast<ggml_context *>(meta), tensor_name.c_str());
        if (it == kept.end() || !like || ggml_nelements(like) != count) {
            error = "foreign: missing in the file: " + tensor_name;
            return nullptr;
        }
        return it->second;
    };
    const int bins = MelFrontend::kFft / 2 + 1;
    const float * filters = need("frontend.mel_filterbank", (int64_t) bins * shape.mels);
    const float * window = need("frontend.window", 400);
    label_w = need("ts.ctc.weight", (int64_t) shape.enc_width * shape.labels);
    const float * label_bias = need("ts.ctc.bias", shape.labels);
    if (!filters || !window || !label_w || !label_bias) {
        return false;
    }
    mel = MelFrontend(filters, shape.mels, window, 400, 0.97f);
    label_b.assign(label_bias, label_bias + shape.labels);

    for (size_t i = 0; i < kinds.size(); ++i) {
        if (!ggml_get_first_tensor(places[i])) {
            continue;
        }
        ggml_backend_buffer_t buffer = ggml_backend_alloc_ctx_tensors_from_buft(places[i], kinds[i]);
        if (!buffer) {
            error = "memory: no room for the weights";
            return false;
        }
        ggml_backend_buffer_set_usage(buffer, GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
        buffers.emplace_back(buffer);
        MLOGI("speech weights: %.0f MB in %s", ggml_backend_buffer_get_size(buffer) / 1e6,
              ggml_backend_buft_name(kinds[i]));
    }

    // Weaving the rows together is work: share it between the cores.
    std::atomic<size_t> next{0};
    std::vector<std::thread> workers;
    for (int w = 0; w < std::max(1, team.size()); ++w) {
        workers.emplace_back([&] {
            for (size_t i = next++; i < copies.size(); i = next++) {
                if (copies[i].from) {
                    ggml_backend_tensor_set(copies[i].to, copies[i].from, 0, ggml_nbytes(copies[i].to));
                }
            }
        });
    }
    for (std::thread & w : workers) {
        w.join();
    }

    std::vector<float> scale((size_t) shape.enc_width);
    std::vector<float> shift((size_t) shape.enc_width);
    for (int l = 0; l < shape.enc_layers; ++l) {
        const std::string block = "enc.blocks." + std::to_string(l) + ".conv.bn.";
        const float * weight = need(block + "weight", shape.enc_width);
        const float * bias = need(block + "bias", shape.enc_width);
        const float * mean = need(block + "running_mean", shape.enc_width);
        const float * variance = need(block + "running_var", shape.enc_width);
        if (!weight || !bias || !mean || !variance) {
            return false;
        }
        for (size_t c = 0; c < scale.size(); ++c) {
            scale[c] = weight[c] / std::sqrt(variance[c] + shape.batch_eps);
            shift[c] = bias[c] - mean[c] * scale[c];
        }
        const std::string to = "enc.blocks." + std::to_string(l) + ".conv.bn";
        ggml_backend_tensor_set(tensors[to + ".scale"], scale.data(), 0, scale.size() * sizeof(float));
        ggml_backend_tensor_set(tensors[to + ".shift"], shift.data(), 0, shift.size() * sizeof(float));
    }
    if (!light) {
        file.forget();
    }
    return true;
}

ggml_tensor * CohereModel::Impl::tensor(const std::string & tensor_name, std::string & missing) {
    const auto it = tensors.find(tensor_name);
    if (it == tensors.end()) {
        if (missing.empty()) {
            missing = tensor_name;
        }
        return nullptr;
    }
    return it->second;
}

bool CohereModel::Impl::take_tensors(std::string & error) {
    std::string missing;
    const auto get = [&](const std::string & tensor_name) { return tensor(tensor_name, missing); };
    const std::string pre = "enc.pre_encode.";
    sub0 = get(pre + "conv.0.weight");
    sub0_b = get(pre + "conv.0.bias");
    for (int i = 0; i < 2; ++i) {
        const std::string depth = pre + "conv." + std::to_string(3 * i + 2);
        const std::string point = pre + "conv." + std::to_string(3 * i + 3);
        sub_depth[i] = get(depth + ".weight");
        sub_depth_b[i] = get(depth + ".bias");
        sub_point[i] = get(point + ".weight");
        sub_point_b[i] = get(point + ".bias");
    }
    sub_out = get(pre + "out.weight");
    sub_out_b = get(pre + "out.bias");
    for (int l = 0; l < shape.enc_layers; ++l) {
        const std::string b = "enc.blocks." + std::to_string(l) + ".";
        EncoderBlock x{};
        const auto feed = [&](const std::string & number) {
            const std::string f = b + "ff" + number + ".";
            return EncoderBlock::Feed{get(b + "norm_ff" + number + ".weight"),
                                      get(f + "gate_proj.weight"), get(f + "gate_proj.bias"),
                                      get(f + "up_proj.weight"), get(f + "up_proj.bias"),
                                      get(f + "down_proj.weight"), get(f + "down_proj.bias")};
        };
        x.feed1 = feed("1");
        x.feed2 = feed("2");
        x.norm_attn = get(b + "norm_attn.weight");
        x.q = get(b + "attn.linear_q.weight");
        x.k = get(b + "attn.linear_k.weight");
        x.v = get(b + "attn.linear_v.weight");
        x.out = get(b + "attn.linear_out.weight");
        x.out_b = get(b + "attn.linear_out.bias");
        x.q_norm = get(b + "attn.q_norm.weight");
        x.k_norm = get(b + "attn.k_norm.weight");
        x.norm_conv = get(b + "norm_conv.weight");
        x.point1 = get(b + "conv.pointwise1.weight");
        x.point1_b = get(b + "conv.pointwise1.bias");
        x.depth = get(b + "conv.depthwise.weight");
        x.depth_b = get(b + "conv.depthwise.bias");
        x.scale = get(b + "conv.bn.scale");
        x.shift = get(b + "conv.bn.shift");
        x.point2 = get(b + "conv.pointwise2.weight");
        x.point2_b = get(b + "conv.pointwise2.bias");
        enc.push_back(x);
    }
    enc_norm = get("enc.final_norm.weight");
    bridge = get("enc_dec_proj.weight");
    embed = get("dec.embed.token.weight");
    head = get("dec.head");
    dec_norm = get("dec.final_norm.weight");
    for (int l = 0; l < shape.dec_layers; ++l) {
        const std::string b = "dec.blocks." + std::to_string(l) + ".";
        DecoderBlock x{};
        x.norm_self = get(b + "norm_self.weight");
        x.q = get(b + "self_attn.q.weight");
        x.k = get(b + "self_attn.k.weight");
        x.v = get(b + "self_attn.v.weight");
        x.out = get(b + "self_attn.out.weight");
        x.q_norm = get(b + "self_attn.q_norm.weight");
        x.k_norm = get(b + "self_attn.k_norm.weight");
        x.norm_cross = get(b + "norm_cross.weight");
        x.cq = get(b + "cross_attn.q.weight");
        x.ck = get(b + "cross_attn.k.weight");
        x.cv = get(b + "cross_attn.v.weight");
        x.cout = get(b + "cross_attn.out.weight");
        x.cq_norm = get(b + "cross_attn.q_norm.weight");
        x.ck_norm = get(b + "cross_attn.k_norm.weight");
        x.norm_feed = get(b + "norm_ff.weight");
        x.gate = get(b + "ffn.gate_proj.weight");
        x.up = get(b + "ffn.up_proj.weight");
        x.down = get(b + "ffn.down_proj.weight");
        dec.push_back(x);
    }
    edge_in = get("ts.boundary.enc_proj.weight");
    edge_in_b = get("ts.boundary.enc_proj.bias");
    edge_step = get("ts.boundary.subframe_emb");
    edge_mel = get("ts.boundary.mel_proj.weight");
    edge_mel_b = get("ts.boundary.mel_proj.bias");
    for (size_t j = 0; j < shape.edge_dilations.size(); ++j) {
        const std::string b = "ts.boundary.blocks." + std::to_string(j) + ".";
        edges.push_back({get(b + "norm.weight"), get(b + "norm.bias"), get(b + "conv.weight"), get(b + "conv.bias"),
                         get(b + "pw.weight"), get(b + "pw.bias")});
    }
    edge_out = get("ts.boundary.classifier.weight");
    edge_out_b = get("ts.boundary.classifier.bias");
    if (!missing.empty()) {
        error = "foreign: missing in the file: " + missing;
        return false;
    }
    // The graphs below trust these sizes.
    const auto fits = [](const ggml_tensor * t, int64_t ne0, int64_t ne1) { return t->ne[0] == ne0 && t->ne[1] == ne1; };
    if (!fits(enc[0].q, shape.enc_width, shape.enc_width) || !fits(bridge, shape.enc_width, shape.dec_width) ||
        !fits(embed, shape.dec_width, shape.vocabulary) ||
        !fits(dec[0].q, shape.dec_width, (int64_t) shape.dec_heads * shape.dec_head) ||
        !fits(dec[0].k, shape.dec_width, (int64_t) shape.dec_kv_heads * shape.dec_head) ||
        !fits(enc[0].depth, shape.kernel, 1) || !fits(edge_step, shape.edge_width, shape.frames_per_step)) {
        error = "foreign: this version of the model is not supported";
        return false;
    }
    return true;
}

bool CohereModel::Impl::load(const std::string & path, int threads, bool light, std::string & error) {
    ggml_context * meta_raw = nullptr;
    gguf_init_params params{true, &meta_raw};
    GgufPtr g(gguf_init_from_file(path.c_str(), params));
    ContextPtr meta(meta_raw);
    if (!file.open(path)) {
        error = std::string("unreadable: ") + std::strerror(errno);
        return false;
    }
    if (!g || !meta) {
        error = "unreadable: its description makes no sense";
        return false;
    }
    ggml_backend_dev_t dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (!dev) {
        error = "cpu: no backend for it";
        return false;
    }
    backend.reset(ggml_backend_dev_init(dev, nullptr));
    if (!backend) {
        error = "cpu: no backend for it";
        return false;
    }
    team.start(backend.get(), threads);
    if (auto set_abort = cpu_proc<ggml_backend_set_abort_callback_t>("ggml_backend_set_abort_callback")) {
        set_abort(backend.get(), [](void * self) { return static_cast<Impl *>(self)->stopped(); }, this);
    }
    if (!read_header(g.get(), error) || !place_weights(g.get(), meta.get(), light, error) || !take_tensors(error)) {
        return false;
    }
    enc_alloc.reset(ggml_gallocr_new(ggml_backend_dev_buffer_type(dev)));
    dec_alloc.reset(ggml_gallocr_new(ggml_backend_dev_buffer_type(dev)));
    return true;
}

// --- listening --------------------------------------------------------------------

namespace {

ggml_tensor * linear(ggml_context * c, ggml_tensor * w, ggml_tensor * b, ggml_tensor * x) {
    x = ggml_mul_mat(c, w, x);
    return b ? ggml_add(c, x, b) : x;
}

ggml_tensor * rms(ggml_context * c, ggml_tensor * x, ggml_tensor * w, float eps) {
    return ggml_mul(c, ggml_rms_norm(c, x, eps), w);
}

ggml_tensor * channel_bias(ggml_context * c, ggml_tensor * x, ggml_tensor * b) {
    return ggml_add(c, x, ggml_reshape_4d(c, b, 1, 1, b->ne[0], 1));
}

// x: [width, height, channels, 1]
ggml_tensor * convolve(ggml_context * c, ggml_tensor * w, ggml_tensor * x, int stride, int pad) {
    ggml_tensor * patches = ggml_im2col(c, w, x, stride, stride, pad, pad, 1, 1, true, GGML_TYPE_F32);
    ggml_tensor * y = ggml_mul_mat(c, ggml_reshape_2d(c, patches, patches->ne[0], patches->ne[1] * patches->ne[2]),
                                   ggml_reshape_2d(c, w, w->ne[0] * w->ne[1] * w->ne[2], w->ne[3]));
    return ggml_reshape_4d(c, y, patches->ne[1], patches->ne[2], w->ne[3], 1);
}

// One convolution over time, x: [channels, frames]
ggml_tensor * convolve_time(ggml_context * c, ggml_tensor * w, ggml_tensor * x, int dilation) {
    const int64_t frames = x->ne[1];
    const int pad = dilation * (int) (w->ne[0] / 2);
    ggml_tensor * t = ggml_cont(c, ggml_transpose(c, x));
    ggml_tensor * patches = ggml_im2col(c, w, ggml_reshape_3d(c, t, frames, x->ne[0], 1), 1, 0, pad, 0, dilation, 0,
                                        false, GGML_TYPE_F32);  // [kernel * channels, frames]
    ggml_tensor * y = ggml_mul_mat(c, ggml_reshape_2d(c, w, w->ne[0] * w->ne[1], w->ne[2]),
                                   ggml_reshape_2d(c, patches, patches->ne[0], frames));
    return y;  // [channels out, frames]
}

} // namespace

// Where words begin and end, every 10 ms: a small network on top of one of the
// encoder's blocks and the sound itself.
ggml_tensor * CohereModel::Impl::edge_head(ggml_context * c, ggml_tensor * mel_in, ggml_tensor * block) {
    const int64_t width = shape.edge_width;
    const int64_t per_step = shape.frames_per_step;
    ggml_tensor * x = linear(c, edge_in, edge_in_b, block);  // [width, steps]
    x = ggml_repeat_4d(c, ggml_reshape_3d(c, x, width, 1, steps), width, per_step, steps, 1);
    x = ggml_reshape_2d(c, ggml_add(c, x, edge_step), width, per_step * steps);
    if (per_step * steps > frames) {
        x = ggml_view_2d(c, x, width, frames, x->nb[1], 0);
    }
    x = ggml_add(c, x, ggml_add(c, convolve_time(c, edge_mel, mel_in, 1), edge_mel_b));
    for (size_t j = 0; j < edges.size(); ++j) {
        const EdgeBlock & b = edges[j];
        ggml_tensor * y = ggml_reshape_3d(c, x, width, frames, 1);
        if (!ggml_is_contiguous(x)) {
            y = ggml_reshape_3d(c, ggml_cont(c, x), width, frames, 1);
        }
        y = ggml_reshape_2d(c, ggml_group_norm(c, y, 1, shape.edge_eps), width, frames);
        y = ggml_add(c, ggml_mul(c, y, b.norm), b.norm_b);
        y = ggml_add(c, convolve_time(c, b.conv, y, shape.edge_dilations[j]), b.conv_b);
        y = linear(c, b.point, b.point_b, ggml_gelu_erf(c, y));
        x = ggml_add(c, x, y);
    }
    return linear(c, edge_out, edge_out_b, x);  // [2, frames]
}

bool CohereModel::Impl::listen(const float * pcm, int64_t count) {
    problem.clear();
    steps = 0;
    frames = MelFrontend::frames(count);
    samples = count;
    if (frames < 16 || !enc_alloc) {
        return false;
    }
    std::vector<float> features;
    mel.compute(pcm, count, features);

    constexpr size_t kNodes = 8192;
    const size_t memory = ggml_tensor_overhead() * kNodes + ggml_graph_overhead_custom(kNodes, false);
    enc_memory.resize(memory);
    enc_context.reset(ggml_init({memory, enc_memory.data(), true}));
    ggml_context * c = enc_context.get();
    ggml_cgraph * graph = ggml_new_graph_custom(c, kNodes, false);
    const Shape & s = shape;

    ggml_tensor * mel_in = ggml_new_tensor_2d(c, GGML_TYPE_F32, s.mels, frames);
    ggml_set_input(mel_in);

    // 10 ms -> 80 ms
    ggml_tensor * x = ggml_reshape_4d(c, mel_in, s.mels, frames, 1, 1);
    x = ggml_silu(c, channel_bias(c, convolve(c, sub0, x, 2, 1), sub0_b));
    for (int i = 0; i < 2; ++i) {
        x = channel_bias(c, ggml_conv_2d_dw_direct(c, sub_depth[i], x, 2, 2, 1, 1, 1, 1), sub_depth_b[i]);
        x = ggml_silu(c, channel_bias(c, convolve(c, sub_point[i], x, 1, 0), sub_point_b[i]));
    }
    steps = (int) x->ne[1];
    x = ggml_cont(c, ggml_permute(c, x, 0, 2, 1, 3));  // [pitches, channels, steps]
    x = linear(c, sub_out, sub_out_b, ggml_reshape_2d(c, x, x->ne[0] * x->ne[1], steps));

    ggml_tensor * positions = ggml_new_tensor_1d(c, GGML_TYPE_I32, steps);
    ggml_set_input(positions);

    const auto feed = [&](const EncoderBlock::Feed & f, ggml_tensor * in) {
        ggml_tensor * h = rms(c, in, f.norm, s.enc_eps);
        h = ggml_swiglu_split(c, linear(c, f.gate, f.gate_b, h), linear(c, f.up, f.up_b, h));
        return ggml_add(c, in, ggml_scale(c, linear(c, f.down, f.down_b, h), s.half_step));
    };
    const auto turn = [&](ggml_tensor * t, ggml_tensor * norm) {
        t = rms(c, ggml_reshape_3d(c, t, s.enc_head, s.enc_heads, steps), norm, s.enc_eps);
        t = ggml_rope_ext(c, t, positions, nullptr, s.enc_head, GGML_ROPE_TYPE_NEOX, 0, s.enc_theta, 1, 0, 1, 0, 0);
        return ggml_permute(c, t, 0, 2, 1, 3);  // [head, steps, heads]
    };
    label_in = nullptr;
    edge_logits = nullptr;
    for (int l = 0; l < s.enc_layers; ++l) {
        const EncoderBlock & b = enc[(size_t) l];
        x = feed(b.feed1, x);
        {
            ggml_tensor * h = rms(c, x, b.norm_attn, s.enc_eps);
            ggml_tensor * q = turn(ggml_mul_mat(c, b.q, h), b.q_norm);
            ggml_tensor * k = turn(ggml_mul_mat(c, b.k, h), b.k_norm);
            ggml_tensor * v = ggml_permute(
                c, ggml_reshape_3d(c, ggml_mul_mat(c, b.v, h), s.enc_head, s.enc_heads, steps), 0, 2, 1, 3);
            h = ggml_flash_attn_ext(c, q, k, v, nullptr, 1.0f / std::sqrt((float) s.enc_head), 0, 0);
            h = linear(c, b.out, b.out_b, ggml_reshape_2d(c, h, s.enc_width, steps));
            x = ggml_add(c, x, h);
        }
        {
            ggml_tensor * h = linear(c, b.point1, b.point1_b, rms(c, x, b.norm_conv, s.enc_eps));
            ggml_tensor * open = ggml_view_2d(c, h, s.enc_width, steps, h->nb[1], (size_t) s.enc_width * h->nb[0]);
            h = ggml_mul(c, ggml_view_2d(c, h, s.enc_width, steps, h->nb[1], 0), ggml_sigmoid(c, open));
            const int side = s.kernel / 2;
            h = ggml_pad_ext(c, ggml_cont(c, ggml_transpose(c, h)), side, side, 0, 0, 0, 0, 0, 0);
            h = ggml_ssm_conv(c, ggml_reshape_3d(c, h, steps + 2 * side, s.enc_width, 1),
                              ggml_reshape_2d(c, b.depth, s.kernel, s.enc_width));
            h = ggml_add(c, ggml_reshape_2d(c, h, s.enc_width, steps), b.depth_b);
            h = ggml_silu(c, ggml_add(c, ggml_mul(c, h, b.scale), b.shift));
            x = ggml_add(c, x, linear(c, b.point2, b.point2_b, h));
        }
        x = feed(b.feed2, x);
        if (l == s.label_layer) {
            label_in = x;
            ggml_set_output(x);
        }
        if (l == s.edge_layer) {
            edge_logits = edge_head(c, mel_in, x);
            ggml_set_output(edge_logits);
            ggml_build_forward_expand(graph, edge_logits);
        }
    }
    ggml_set_output(x);  // looked at below, see numbers_of()
    enc_out = ggml_mul_mat(c, bridge, rms(c, x, enc_norm, s.enc_eps));  // [decoder width, steps]
    ggml_set_output(enc_out);
    ggml_build_forward_expand(graph, enc_out);

    // What the decoder needs of it again and again.
    cross_k.clear();
    cross_v.clear();
    for (const DecoderBlock & b : dec) {
        ggml_tensor * k = ggml_reshape_3d(c, ggml_mul_mat(c, b.ck, enc_out), s.dec_head, s.dec_heads, steps);
        k = ggml_cont(c, ggml_permute(c, rms(c, k, b.ck_norm, s.dec_eps), 0, 2, 1, 3));
        ggml_tensor * v = ggml_reshape_3d(c, ggml_mul_mat(c, b.cv, enc_out), s.dec_head, s.dec_heads, steps);
        v = ggml_cont(c, ggml_permute(c, v, 0, 2, 1, 3));
        ggml_set_output(k);
        ggml_set_output(v);
        ggml_build_forward_expand(graph, k);
        ggml_build_forward_expand(graph, v);
        cross_k.push_back(k);
        cross_v.push_back(v);
    }

    if (!ggml_gallocr_alloc_graph(enc_alloc.get(), graph)) {
        problem = "memory: no room to listen";
        steps = 0;
        return false;
    }
    ggml_backend_tensor_set(mel_in, features.data(), 0, features.size() * sizeof(float));
    std::vector<int32_t> at((size_t) steps);
    for (int i = 0; i < steps; ++i) {
        at[(size_t) i] = i;
    }
    ggml_backend_tensor_set(positions, at.data(), 0, at.size() * sizeof(int32_t));
    if (ggml_backend_graph_compute(backend.get(), graph) != GGML_STATUS_SUCCESS || stopped()) {
        problem = "compute: listening broke off";
        steps = 0;
        return false;
    }
    // From here on these are plain numbers. Without this every graph that uses
    // them would compute the whole encoder again.
    const auto detach = [](ggml_tensor * t) {
        t->op = GGML_OP_NONE;
        std::fill(std::begin(t->src), std::end(t->src), nullptr);
    };
    std::for_each(cross_k.begin(), cross_k.end(), detach);
    std::for_each(cross_v.begin(), cross_v.end(), detach);

    std::vector<float> heard;
    if (!numbers_of(x, heard) || !numbers_of(enc_out, heard)) {
        problem = "numbers: what was heard are none";
        steps = 0;
        return false;
    }
    return true;
}

// --- writing ------------------------------------------------------------------------

bool CohereModel::Impl::make_cache(int rows) {
    if (cache_buffer && cache_rows >= rows) {
        return true;
    }
    cache_buffer.reset();
    cache_context.reset(ggml_init({ggml_tensor_overhead() * 4, nullptr, true}));
    ggml_context * c = cache_context.get();
    cache_k = ggml_new_tensor_4d(c, GGML_TYPE_F32, shape.dec_head, rows, shape.dec_kv_heads, shape.dec_layers);
    cache_v = ggml_new_tensor_4d(c, GGML_TYPE_F32, shape.dec_head, rows, shape.dec_kv_heads, shape.dec_layers);
    cache_buffer.reset(ggml_backend_alloc_ctx_tensors(c, backend.get()));
    cache_rows = cache_buffer ? rows : 0;
    return cache_buffer != nullptr;
}

// Feeds some tokens to the decoder at once. Each has its own past: a list of
// rows in the common cache. That way four readings of the same sound share
// their common beginning and nothing has to be copied when one of them splits.
bool CohereModel::Impl::step(const std::vector<Cell> & cells, int first_row, std::vector<float> & logits) {
    const Shape & s = shape;
    const int n = (int) cells.size();
    size_t past = 0;
    for (const Cell & cell : cells) {
        past = std::max(past, cell.rows.size());
    }
    const int columns = (int) (past + 31) / 32 * 32;  // a rounded size keeps the memory plan valid for many steps

    constexpr size_t kNodes = 2048;
    const size_t memory = ggml_tensor_overhead() * kNodes + ggml_graph_overhead_custom(kNodes, false);
    dec_memory.resize(memory);
    ContextPtr context(ggml_init({memory, dec_memory.data(), true}));
    ggml_context * c = context.get();
    ggml_cgraph * graph = ggml_new_graph_custom(c, kNodes, false);

    ggml_tensor * token = ggml_new_tensor_1d(c, GGML_TYPE_I32, n);
    ggml_tensor * position = ggml_new_tensor_1d(c, GGML_TYPE_I32, n);
    ggml_tensor * rows = ggml_new_tensor_2d(c, GGML_TYPE_I32, columns, n);
    ggml_tensor * mask = ggml_new_tensor_4d(c, GGML_TYPE_F16, columns, 1, 1, 1);
    for (ggml_tensor * t : {token, position, rows, mask}) {
        ggml_set_input(t);
    }
    const float scale = 1.0f / std::sqrt((float) s.dec_head);
    const int64_t inner = (int64_t) s.dec_heads * s.dec_head;

    ggml_tensor * x = ggml_get_rows(c, embed, token);  // [width, n]
    for (int l = 0; l < s.dec_layers; ++l) {
        const DecoderBlock & b = dec[(size_t) l];
        {
            ggml_tensor * h = rms(c, x, b.norm_self, s.dec_eps);
            const auto turn = [&](ggml_tensor * w, ggml_tensor * norm, int heads) {
                ggml_tensor * t = rms(c, ggml_reshape_3d(c, ggml_mul_mat(c, w, h), s.dec_head, heads, n), norm, s.dec_eps);
                return ggml_rope_ext(c, t, position, nullptr, s.dec_head, GGML_ROPE_TYPE_NEOX, 0, s.dec_theta, 1, 0, 1, 0, 0);
            };
            ggml_tensor * q = turn(b.q, b.q_norm, s.dec_heads);
            ggml_tensor * k = turn(b.k, b.k_norm, s.dec_kv_heads);
            ggml_tensor * v = ggml_reshape_3d(c, ggml_mul_mat(c, b.v, h), s.dec_head, s.dec_kv_heads, n);
            const auto store = [&](ggml_tensor * t, ggml_tensor * cache) {
                ggml_tensor * to = ggml_view_3d(c, cache, s.dec_head, n, s.dec_kv_heads, cache->nb[1], cache->nb[2],
                                                (size_t) l * cache->nb[3] + (size_t) first_row * cache->nb[1]);
                ggml_build_forward_expand(graph, ggml_cpy(c, ggml_permute(c, t, 0, 2, 1, 3), to));
                return ggml_view_3d(c, cache, s.dec_head, cache_rows, s.dec_kv_heads, cache->nb[1], cache->nb[2],
                                    (size_t) l * cache->nb[3]);
            };
            ggml_tensor * all_k = store(k, cache_k);
            ggml_tensor * all_v = store(v, cache_v);
            q = ggml_reshape_4d(c, q, s.dec_head, 1, s.dec_heads, n);
            h = ggml_flash_attn_ext_rows(c, q, all_k, all_v, mask, rows, scale, 0, 0);
            x = ggml_add(c, x, ggml_mul_mat(c, b.out, ggml_reshape_2d(c, h, inner, n)));
        }
        {
            ggml_tensor * h = ggml_mul_mat(c, b.cq, rms(c, x, b.norm_cross, s.dec_eps));
            h = rms(c, ggml_reshape_3d(c, h, s.dec_head, s.dec_heads, n), b.cq_norm, s.dec_eps);
            h = ggml_flash_attn_ext(c, ggml_permute(c, h, 0, 2, 1, 3), cross_k[(size_t) l], cross_v[(size_t) l], nullptr,
                                    scale, 0, 0);
            x = ggml_add(c, x, ggml_mul_mat(c, b.cout, ggml_reshape_2d(c, h, inner, n)));
        }
        {
            ggml_tensor * h = rms(c, x, b.norm_feed, s.dec_eps);
            h = ggml_swiglu_split(c, ggml_mul_mat(c, b.gate, h), ggml_mul_mat(c, b.up, h));
            x = ggml_add(c, x, ggml_mul_mat(c, b.down, h));
        }
    }
    ggml_set_output(x);  // looked at below, see numbers_of()
    ggml_tensor * out = ggml_mul_mat(c, head, rms(c, x, dec_norm, s.dec_eps));  // [vocabulary, n]
    ggml_set_output(out);
    ggml_build_forward_expand(graph, out);

    if (!ggml_gallocr_alloc_graph(dec_alloc.get(), graph)) {
        problem = "memory: no room to write";
        return false;
    }
    std::vector<int32_t> values((size_t) n);
    for (int i = 0; i < n; ++i) {
        values[(size_t) i] = cells[(size_t) i].token;
    }
    ggml_backend_tensor_set(token, values.data(), 0, values.size() * sizeof(int32_t));
    for (int i = 0; i < n; ++i) {
        values[(size_t) i] = cells[(size_t) i].position;
    }
    ggml_backend_tensor_set(position, values.data(), 0, values.size() * sizeof(int32_t));
    values.assign((size_t) columns * (size_t) n, -1);  // -1: nothing there
    for (int i = 0; i < n; ++i) {
        std::copy(cells[(size_t) i].rows.begin(), cells[(size_t) i].rows.end(), values.begin() + (ptrdiff_t) i * columns);
    }
    ggml_backend_tensor_set(rows, values.data(), 0, values.size() * sizeof(int32_t));
    const std::vector<uint16_t> zeros((size_t) columns, 0);
    ggml_backend_tensor_set(mask, zeros.data(), 0, zeros.size() * sizeof(uint16_t));

    if (ggml_backend_graph_compute(backend.get(), graph) != GGML_STATUS_SUCCESS || stopped()) {
        problem = "compute: writing broke off";
        return false;
    }
    std::vector<float> inside;
    if (!numbers_of(x, inside) || !numbers_of(out, logits)) {
        problem = "numbers: what is to be written are none";
        return false;
    }
    return true;
}

namespace {

// What the search knows about one reading of the sound while it is written.
struct Branch {
    int32_t node = -1;    // its last token in the tree below
    float acoustic = 0;
    float price = 0;
    Spelling spelling;
};

struct Node {
    int32_t token;
    int32_t parent;
    int32_t row;
    float logp;
};

} // namespace

bool CohereModel::Impl::read(const ReadOptions & options, std::vector<Reading> & out) {
    out.clear();
    if (steps < 1) {
        return false;
    }
    const Shape & s = shape;
    const int beams = std::max(1, std::min(options.beams, 8));
    constexpr int kChoices = 16;  // for every reading, how many next tokens are looked at

    std::vector<int32_t> prompt = s.prompt;
    prompt.push_back(s.verbatim);
    int32_t language = s.any_language;
    for (size_t i = 0; i < s.languages.size(); ++i) {
        if (s.languages[i] == options.language) {
            language = s.language_ids[i];
        }
    }
    prompt.push_back(language);
    const int begin = (int) prompt.size();
    // Nobody speaks more than about 14 tokens a second.
    const int limit = std::min(s.longest - begin - 1, 48 + (int) (samples * 14 / CohereModel::kRate));
    if (!make_cache(begin + limit * beams)) {
        problem = "memory: no room to write";
        return false;
    }

    std::vector<Cell> cells;
    for (int i = 0; i < begin; ++i) {
        Cell cell{prompt[(size_t) i], i, {}};
        for (int r = 0; r <= i; ++r) {
            cell.rows.push_back(r);
        }
        cells.push_back(std::move(cell));
    }
    std::vector<float> logits;
    if (!step(cells, 0, logits)) {
        return false;
    }
    logits.erase(logits.begin(), logits.end() - s.vocabulary);  // only the last one matters

    const Lexicon * lexicon = options.lexicon && !options.lexicon->empty() ? options.lexicon : nullptr;
    std::vector<Node> tree;
    std::vector<Branch> live(1);
    struct Done {
        int32_t node;
        float end_logp, acoustic, price, score;
        int length;
    };
    std::vector<Done> done;
    struct Choice {
        float total;
        int branch;
        int32_t token;
        float logp;
        float price;
        Spelling spelling;
    };
    std::vector<Choice> choices;
    std::vector<std::pair<float, int32_t>> best;
    int row = begin;

    for (int written = 0; written < limit; ++written) {
        choices.clear();
        for (size_t b = 0; b < live.size(); ++b) {
            const float * line = logits.data() + b * (size_t) s.vocabulary;
            float top = kNever;
            for (int i = 0; i < s.vocabulary; ++i) {
                top = std::max(top, line[i]);
            }
            double sum = 0;
            best.clear();
            float floor = kNever;
            for (int i = 0; i < s.vocabulary; ++i) {
                const float v = line[i] - top;
                if (v > -30.0f) {
                    sum += std::exp((double) v);
                }
                if (v > floor || (int) best.size() < kChoices) {
                    if (control[(size_t) i] && i != s.end) {
                        continue;
                    }
                    best.emplace_back(v, i);
                    std::push_heap(best.begin(), best.end(), std::greater<>());
                    if ((int) best.size() > kChoices) {
                        std::pop_heap(best.begin(), best.end(), std::greater<>());
                        best.pop_back();
                    }
                    floor = (int) best.size() == kChoices ? best.front().first : kNever;
                }
            }
            const float norm = (float) std::log(sum);
            const Branch & from = live[b];
            for (const auto & [value, id] : best) {
                Choice choice{0, (int) b, id, value - norm, 0, from.spelling};
                if (lexicon) {
                    choice.price = id == s.end ? lexicon->finish(choice.spelling, options.price)
                                               : lexicon->write(choice.spelling, letters[(size_t) id], options.price);
                }
                choice.total = from.acoustic + choice.logp - from.price - choice.price;
                choices.push_back(choice);
            }
        }
        std::stable_sort(choices.begin(), choices.end(), [](const Choice & a, const Choice & b) { return a.total > b.total; });

        std::vector<Branch> next;
        cells.clear();
        for (const Choice & choice : choices) {
            if ((int) next.size() >= beams) {
                break;
            }
            const Branch & from = live[(size_t) choice.branch];
            const float acoustic = from.acoustic + choice.logp;
            const float price = from.price + choice.price;
            if (choice.token == s.end) {
                done.push_back({from.node, choice.logp, acoustic, price, (acoustic - price) / (float) (written + 1), written});
                continue;
            }
            Branch branch{(int32_t) tree.size(), acoustic, price, choice.spelling};
            tree.push_back({choice.token, from.node, row + (int32_t) next.size(), choice.logp});
            next.push_back(branch);
        }
        std::stable_sort(done.begin(), done.end(), [](const Done & a, const Done & b) { return a.score > b.score; });
        if (next.empty()) {
            break;
        }
        if (!done.empty() && written > 0) {
            float hope = kNever;
            for (const Branch & b : next) {
                hope = std::max(hope, (b.acoustic - b.price) / (float) (written + 2));
            }
            if (beams == 1 || ((int) done.size() >= beams && done.front().score >= hope) ||
                done.front().score >= hope + 0.5f) {
                break;
            }
        }
        live = std::move(next);
        if (written + 1 == limit) {
            break;
        }
        for (const Branch & b : live) {
            const Node & node = tree[(size_t) b.node];
            Cell cell{node.token, begin + written, {}};
            for (int32_t at = b.node; at >= 0; at = tree[(size_t) at].parent) {
                cell.rows.push_back(tree[(size_t) at].row);
            }
            for (int r = begin - 1; r >= 0; --r) {
                cell.rows.push_back(r);
            }
            cells.push_back(std::move(cell));
        }
        if (!step(cells, row, logits)) {
            return false;
        }
        row += (int) live.size();
    }
    if (done.empty()) {  // it never came to an end
        for (const Branch & b : live) {
            if (b.node >= 0) {
                done.push_back({b.node, 0, b.acoustic, b.price, (b.acoustic - b.price) / (float) limit, limit});
            }
        }
    }
    for (const Done & d : done) {
        if (out.size() >= 8) {
            break;
        }
        Reading reading;
        for (int32_t at = d.node; at >= 0; at = tree[(size_t) at].parent) {
            reading.tokens.push_back(tree[(size_t) at].token);
            reading.logp.push_back(tree[(size_t) at].logp);
        }
        std::reverse(reading.tokens.begin(), reading.tokens.end());
        std::reverse(reading.logp.begin(), reading.logp.end());
        reading.logp.push_back(d.end_logp);
        reading.acoustic = d.acoustic;
        reading.price = d.price;
        reading.score = d.score;
        reading.text = join(reading.tokens.data(), reading.tokens.size());
        while (!reading.text.empty() && reading.text.front() == ' ') {
            reading.text.erase(0, 1);
        }
        out.push_back(std::move(reading));
    }
    return !out.empty();
}

std::string CohereModel::Impl::join(const int32_t * from, size_t count) const {
    std::string out;
    std::string pending;  // single bytes that together make a character
    const auto flush = [&] {
        for (size_t i = 0; i < pending.size();) {
            utf8_append(out, utf8_next(pending, i));
        }
        pending.clear();
    };
    for (size_t i = 0; i < count; ++i) {
        const size_t id = (size_t) from[i];
        if (bytes[id] >= 0) {
            pending += (char) bytes[id];
        } else {
            flush();
            out += texts[id];
        }
    }
    flush();
    return out;
}

// --- when each word was said ----------------------------------------------------------

// Cuts text into tokens the way the tokenizer does: join the pair with the
// lowest rank until no pair is left that the rules know.
void CohereModel::Impl::encode(const std::string & text, std::vector<int32_t> & out) const {
    std::vector<int32_t> symbols;
    const auto add = [&](const std::string & piece) {
        const auto it = ids.find(piece);
        if (it != ids.end()) {
            symbols.push_back(it->second);
            return;
        }
        char name_of_byte[8];
        for (unsigned char b : piece) {
            std::snprintf(name_of_byte, sizeof(name_of_byte), "<0x%02X>", b);
            const auto byte = ids.find(name_of_byte);
            if (byte != ids.end()) {
                symbols.push_back(byte->second);
            }
        }
    };
    add(kWordStart);
    for (size_t i = 0; i < text.size();) {
        const size_t from = i;
        utf8_next(text, i);
        add(text.substr(from, i - from));
    }
    while (symbols.size() > 1) {
        int32_t lowest = std::numeric_limits<int32_t>::max();
        size_t where = 0;
        int32_t joined = 0;
        for (size_t i = 0; i + 1 < symbols.size(); ++i) {
            const auto it = merges.find((uint64_t) symbols[i] << 32 | (uint32_t) symbols[i + 1]);
            if (it != merges.end() && it->second.first < lowest) {
                lowest = it->second.first;
                where = i;
                joined = it->second.second;
            }
        }
        if (lowest == std::numeric_limits<int32_t>::max()) {
            break;
        }
        symbols[where] = joined;
        symbols.erase(symbols.begin() + (ptrdiff_t) where + 1);
    }
    out.insert(out.end(), symbols.begin(), symbols.end());
}

namespace {

// Small letters and digits only: what the head for word times was trained on.
std::string bare_word(const std::string & text) {
    std::string out;
    for (size_t i = 0; i < text.size();) {
        const char32_t c = utf8_next(text, i);
        const Letter l = letter_of(c);
        if (l.script == Script::None) {
            continue;
        }
        const char32_t low = to_lower(c);
        utf8_append(out, low == U'ς' ? U'σ' : low);
    }
    return out;
}

float dot(const float * a, const float * b, size_t n) {
    float sum[8] = {};
    for (size_t i = 0; i + 8 <= n; i += 8) {
        for (size_t k = 0; k < 8; ++k) {
            sum[k] += a[i + k] * b[i + k];
        }
    }
    return ((sum[0] + sum[1]) + (sum[2] + sum[3])) + ((sum[4] + sum[5]) + (sum[6] + sum[7]));
}

// Calls work(i) for i = 0 ... n - 1 on several threads.
template <typename Work>
void share_out(size_t n, int threads, const Work & work) {
    const size_t stride = std::min<size_t>((size_t) std::max(1, threads), std::max<size_t>(n, 1));
    const auto part = [&](size_t first) {
        for (size_t i = first; i < n; i += stride) {
            work(i);
        }
    };
    std::vector<std::thread> workers;
    for (size_t w = 1; w < stride; ++w) {
        workers.emplace_back(part, w);
    }
    part(0);
    for (std::thread & w : workers) {
        w.join();
    }
}

// Which frames belong to which label, by the most likely path through the text.
// line(t, i): strength of label i at frame t, and of "nothing" for i = -1.
template <typename Line>
bool follow_text(int frames, const std::vector<int32_t> & text, const Line & line, std::vector<Span32> & out) {
    const int n = (int) text.size();
    const int states = 2 * n + 1;  // nothing, first label, nothing, second label, ...
    std::vector<float> now((size_t) states, kNever);
    std::vector<float> before((size_t) states, kNever);
    std::vector<uint8_t> back((size_t) frames * (size_t) states, 0);
    now[0] = line(0, -1);
    now[1] = line(0, 0);
    for (int t = 1; t < frames; ++t) {
        std::swap(now, before);
        uint8_t * moves = back.data() + (size_t) t * (size_t) states;
        const float silence = line(t, -1);
        for (int i = 0; i < states; ++i) {
            float best = before[(size_t) i];
            uint8_t move = 0;
            if (i > 0 && before[(size_t) i - 1] > best) {
                best = before[(size_t) i - 1];
                move = 1;
            }
            // The silence between two labels may be left out unless they are the same.
            if (i > 1 && (i & 1) && text[(size_t) (i / 2)] != text[(size_t) (i / 2 - 1)] && before[(size_t) i - 2] > best) {
                best = before[(size_t) i - 2];
                move = 2;
            }
            moves[i] = move;
            now[(size_t) i] = best == kNever ? kNever : best + ((i & 1) ? line(t, i / 2) : silence);
        }
    }
    int at = now[(size_t) states - 1] > now[(size_t) states - 2] ? states - 1 : states - 2;
    if (now[(size_t) at] == kNever) {
        return false;
    }
    out.assign((size_t) n, {-1, -1});
    for (int t = frames - 1; t >= 0; --t) {
        if (at & 1) {
            Span32 & span = out[(size_t) (at / 2)];
            span.begin = t;
            span.end = span.end < 0 ? t + 1 : span.end;
        }
        at -= back[(size_t) t * (size_t) states + (size_t) at];
    }
    return std::all_of(out.begin(), out.end(), [](const Span32 & s) { return s.begin >= 0; });
}

} // namespace

bool CohereModel::Impl::words(const Reading & reading, const ReadOptions & options, std::vector<HeardWord> & out) {
    out.clear();
    if (steps < 1) {
        return false;
    }
    // Tokens to words. Languages without spaces become one "word" for each token.
    const bool spaces = options.language != "zh" && options.language != "ja";
    std::vector<std::vector<int32_t>> pieces;
    for (size_t i = 0; i < reading.tokens.size(); ++i) {
        const int32_t id = reading.tokens[i];
        const std::string & text = texts[(size_t) id];
        if (bytes[(size_t) id] < 0 && text.find_first_not_of(' ') == std::string::npos && (pieces.empty() || !spaces)) {
            continue;  // all that is written about silence
        }
        if (pieces.empty() || !spaces || (!text.empty() && text[0] == ' ')) {
            pieces.emplace_back();
            out.emplace_back();
            out.back().confidence = 1;
        }
        pieces.back().push_back(id);
        // A doubtful comma is no doubtful word.
        const Lexicon::Letters & own = letters[(size_t) id];
        const bool sounds = bytes[(size_t) id] >= 0 ||
                            std::any_of(own.begin(), own.end(), [](const Letter & l) { return l.script != Script::None; });
        if (sounds) {
            out.back().confidence = std::min(out.back().confidence, std::exp(reading.logp[i]));
        }
    }
    for (size_t w = 0; w < out.size(); ++w) {
        std::string text = join(pieces[w].data(), pieces[w].size());
        text.erase(0, std::min(text.find_first_not_of(' '), text.size()));
        out[w].text = text;
        if (options.lexicon && options.lexicon->strange(text)) {
            out[w].confidence *= kStrange;
            out[w].strange = true;
        }
    }

    // The labels of every word, for the head that knows when they sound.
    std::vector<int32_t> text;                       // index into `rows`
    std::vector<int32_t> rows;                       // different labels
    std::unordered_map<int32_t, int32_t> row_of;
    std::vector<std::pair<int, int>> range(out.size());  // of each word in `text`
    for (size_t w = 0; w < out.size(); ++w) {
        range[w].first = (int) text.size();
        std::vector<int32_t> encoded_word;
        const std::string bare = bare_word(out[w].text);
        if (!bare.empty()) {
            encode(bare, encoded_word);
        }
        for (int32_t id : encoded_word) {
            const int32_t label = labels[(size_t) id];
            if (label >= 0 && label < shape.blank) {
                const auto it = row_of.emplace(label, (int32_t) rows.size());
                if (it.second) {
                    rows.push_back(label);
                }
                text.push_back(it.first->second);
            }
        }
        range[w].second = (int) text.size();
    }

    std::vector<Span32> spans;
    int parts = 1;
    bool timed = false;
    if (!text.empty()) {
        const size_t width = (size_t) shape.enc_width;
        std::vector<float> hidden(width * (size_t) steps);
        ggml_backend_tensor_get(label_in, hidden.data(), 0, hidden.size() * sizeof(float));
        rows.push_back(shape.blank);
        // Only these labels: the others would not change which path is best.
        std::vector<float> strength(rows.size() * (size_t) steps);
        share_out(rows.size(), team.size(), [&](size_t r) {
            for (size_t t = 0; t < (size_t) steps; ++t) {
                strength[r * (size_t) steps + t] =
                    dot(label_w + (size_t) rows[r] * width, hidden.data() + t * width, width) + label_b[(size_t) rows[r]];
            }
        });
        const size_t blank = rows.size() - 1;
        // Every label needs a frame, and equal neighbours one between them. For
        // somebody who speaks very fast each frame counts twice.
        int needed = (int) text.size();
        for (size_t i = 1; i < text.size(); ++i) {
            needed += text[i] == text[i - 1];
        }
        parts = needed <= steps ? 1 : 2;
        timed = follow_text(steps * parts, text, [&](int t, int i) {
            return strength[(i < 0 ? blank : (size_t) text[(size_t) i]) * (size_t) steps + (size_t) (t / parts)];
        }, spans);
    }

    const int64_t length = samples * 1000 / CohereModel::kRate;
    if (!timed) {
        // Too much text for so little sound: share the time out by length.
        size_t total = 0;
        for (const HeardWord & w : out) {
            total += w.text.size() + 1;
        }
        size_t at = 0;
        for (HeardWord & w : out) {
            w.t0_ms = length * (int64_t) at / (int64_t) std::max<size_t>(total, 1);
            at += w.text.size() + 1;
            w.t1_ms = length * (int64_t) at / (int64_t) std::max<size_t>(total, 1);
        }
        return true;
    }

    // The path tells the place to about a tenth of a second. The other head
    // knows the edges of words better: near every edge take its best frame, in
    // an order that makes sense.
    std::vector<size_t> spoken;
    for (size_t w = 0; w < out.size(); ++w) {
        if (range[w].second > range[w].first) {
            spoken.push_back(w);
        }
    }
    std::vector<float> edge((size_t) frames * 2);
    ggml_backend_tensor_get(edge_logits, edge.data(), 0, edge.size() * sizeof(float));
    const auto score = [&](int which, int frame) {
        const float v = edge[(size_t) std::min(frame, frames - 1) * 2 + (size_t) which];
        return (double) (std::min(v, 0.0f) - std::log1p(std::exp(-std::fabs(v))));
    };
    struct Window {
        int low = 0;
        std::vector<double> best;    // the best sum with this edge at or before a place
        std::vector<int> best_at;
        std::vector<int> from;       // the place of the edge before
        std::vector<double> value;
    };
    std::vector<Window> windows(spoken.size() * 2);
    const int per_step = shape.frames_per_step / parts;
    bool placed = true;
    for (size_t e = 0; placed && e < windows.size(); ++e) {
        const auto & r = range[spoken[e / 2]];
        const bool is_end = e & 1;
        const int anchor = is_end ? spans[(size_t) r.second - 1].end * per_step : spans[(size_t) r.first].begin * per_step;
        Window & w = windows[e];
        w.low = std::max(0, anchor - shape.edge_window);
        const int high = std::min(frames, anchor + shape.edge_window);
        const int gap = is_end ? shape.edge_shortest : 0;
        placed = high >= w.low;
        bool any = false;
        for (int at = w.low; at <= high; ++at) {
            double value = score(is_end, at) - (double) shape.edge_penalty * std::abs(at - anchor);
            int from = -1;
            if (e > 0) {
                const Window & p = windows[e - 1];
                const int latest = std::min(at - gap - p.low, (int) p.best.size() - 1);
                if (latest >= 0 && p.best[(size_t) latest] > -1e17) {
                    value += p.best[(size_t) latest];
                    from = p.best_at[(size_t) latest];
                } else {
                    value = -1e18;
                }
            }
            any = any || value > -1e17;
            w.value.push_back(value);
            w.from.push_back(from);
            const bool better = w.best.empty() || value >= w.best.back();
            w.best.push_back(better ? value : w.best.back());
            w.best_at.push_back(better ? at : w.best_at.back());
        }
        placed = placed && any;
    }
    std::vector<int> places(windows.size());
    if (placed) {
        int at = windows.back().best_at.back();
        for (size_t e = windows.size(); e-- > 0;) {
            places[e] = at;
            at = windows[e].from[(size_t) (at - windows[e].low)];
        }
    } else {
        for (size_t e = 0; e < windows.size(); ++e) {
            const auto & r = range[spoken[e / 2]];
            places[e] = (e & 1) ? spans[(size_t) r.second - 1].end * per_step : spans[(size_t) r.first].begin * per_step;
        }
    }
    int64_t last = 0;
    size_t next = 0;
    for (size_t w = 0; w < out.size(); ++w) {
        if (next < spoken.size() && spoken[next] == w) {
            out[w].t0_ms = std::max<int64_t>(last, std::min<int64_t>(places[next * 2] * 10, length));
            out[w].t1_ms = std::max(out[w].t0_ms, std::min<int64_t>(places[next * 2 + 1] * 10, length));
            last = out[w].t1_ms;
            ++next;
        } else {
            out[w].t0_ms = out[w].t1_ms = last;  // a lone dash or symbol
        }
    }

    // Next to a sentence that is missing in the text a word is easily torn in two.
    // The larger part is where it was said.
    for (size_t w = 0; w < out.size(); ++w) {
        HeardWord & word = out[w];
        for (int i = range[w].first + 1; i < range[w].second; ++i) {
            const int64_t t0 = (int64_t) spans[(size_t) i - 1].end * per_step * 10;
            const int64_t t1 = (int64_t) spans[(size_t) i].begin * per_step * 10;
            if (t1 - t0 < kTornMs) {
                continue;
            }
            if (2 * (i - range[w].first) >= range[w].second - range[w].first) {
                word.t1_ms = std::max(word.t0_ms, std::min(word.t1_ms, t0));
                break;
            }
            word.t0_ms = std::min(word.t1_ms, std::max(word.t0_ms, t1));
        }
    }
    return true;
}

// --- the outside ------------------------------------------------------------------------

CohereModel::CohereModel() = default;
CohereModel::~CohereModel() = default;

bool CohereModel::recognises(const std::string & path) {
    FILE * f = std::fopen(path.c_str(), "rb");
    if (!f) {
        return false;
    }
    // "GGUF", version, two counts, and then the first key, which is the architecture.
    std::vector<char> start(256);
    start.resize(std::fread(start.data(), 1, start.size(), f));
    std::fclose(f);
    const std::string text(start.begin(), start.end());
    return text.compare(0, 4, "GGUF") == 0 && text.find("general.architecture") != std::string::npos &&
           text.find(kArchitecture) != std::string::npos;
}

bool CohereModel::load(const std::string & path, int threads, bool light, std::string & error) {
    impl_ = std::make_unique<Impl>();
    if (!impl_->load(path, threads, light, error)) {
        impl_.reset();
        return false;
    }
    return true;
}

std::string CohereModel::name() const {
    return impl_ ? impl_->name : "";
}

bool CohereModel::speaks(const std::string & language) const {
    return impl_ && std::find(impl_->shape.languages.begin(), impl_->shape.languages.end(), language) !=
                        impl_->shape.languages.end();
}

int CohereModel::max_samples() const {
    return impl_ ? (int) (impl_->shape.seconds * kRate) : 0;
}

void CohereModel::watch(const std::atomic<bool> * cancel) {
    if (impl_) {
        impl_->cancel = cancel;
    }
}

bool CohereModel::listen(const float * pcm, int64_t samples) {
    return impl_ && impl_->listen(pcm, samples);
}

bool CohereModel::read(const ReadOptions & options, std::vector<Reading> & out) {
    return impl_ && impl_->read(options, out);
}

bool CohereModel::words(const Reading & reading, const ReadOptions & options, std::vector<HeardWord> & out) {
    return impl_ && impl_->words(reading, options, out);
}

std::string CohereModel::problem() const {
    return impl_ ? impl_->problem : "";
}

bool CohereModel::encoded(std::vector<float> & out, int & frames, int & width) const {
    if (!impl_ || impl_->steps < 1) {
        return false;
    }
    frames = impl_->steps;
    width = impl_->shape.dec_width;
    out.resize((size_t) frames * (size_t) width);
    ggml_backend_tensor_get(impl_->enc_out, out.data(), 0, out.size() * sizeof(float));
    return true;
}

} // namespace mneme
