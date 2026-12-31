// Tests of everything that reads and writes letters. Exit code 0 = all passed.
//   text_test [folder of the dictionaries]
#include "letters.h"
#include "lexicon.h"
#include "text.h"
#include "wording.h"

#include <algorithm>
#include <cstdio>
#include <functional>
#include <string>
#include <vector>

using namespace mneme;

static int failures = 0;

static void check(bool ok, const char * what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    failures += ok ? 0 : 1;
}

static void alphabets() {
    const auto of = [](const char * text) {
        size_t i = 0;
        return alphabet(utf8_next(text, i));
    };
    check(of("ή") == GREEK && of("ΐ") == GREEK && of("ὦ") == GREEK && of("Σ") == GREEK, "Greek of all times");
    check(of("w") == LATIN && of("Q") == LATIN, "plain Latin");
    check(of("7") == 0 && of("«") == 0 && of("€") == 0 && of("🧠") == 0 && of("·") == 0, "signs and pictures belong to no alphabet");
    check(of("เ") > LATIN && of("ж") > LATIN && of("ì") > LATIN && of("漢") > LATIN && of("ع") > LATIN, "other letters");
    check(of("ж") == of("ђ") && of("漢") == of("の") && of("각") == of("힣"), "letters that are written together have the same number");
    check(of("เ") != of("ж") && of("漢") != of("각") && of("é") != of("ж"), "and others have not");
    for (const char * wish : {"Μετάφρασε στα αγγλικά: καλημέρα", "μετεφρασε το", "Πώς λένε ευχαριστώ στα ρωσικά;", "γράψε το στα κινεζικα", "Translate this"}) {
        check(wants_another_language(wish), wish);
    }
    for (const char * wish : {"Γράψε μου ένα ποίημα για τη θάλασσα", "Τι είπαμε στα γενέθλια;", "στα ψιλά", "", "στα "}) {
        check(!wants_another_language(wish), wish);
    }
}

static void streaming() {
    const std::string mnimi = "μνήμη";
    check(utf8_complete_prefix(mnimi) == mnimi.size(), "complete text stays whole");
    check(utf8_complete_prefix(mnimi.substr(0, 3)) == 2, "half a Greek letter is held back");
    const std::string brain = "\xF0\x9F\xA7\xA0";
    check(utf8_complete_prefix(brain.substr(0, 3)) == 0, "three quarters of an emoji are held back");
    check(utf8_complete_prefix("") == 0, "empty text");

    {
        // every byte arrives alone, the text comes out whole and never broken
        StreamFilter f({"<|im_end|>"});
        std::string out;
        bool clean = true;
        for (char c : mnimi + " " + brain) {
            const std::string part = f.push(std::string(1, c));
            clean = clean && utf8_complete_prefix(part) == part.size();
            out += part;
        }
        out += f.flush();
        check(clean && out == mnimi + " " + brain, "byte by byte streaming");
    }
    {
        StreamFilter f({"<|im_end|>", "\nUser:"});
        std::string out = f.push("Γεια σου<|im");
        check(out == "Γεια σου", "beginning of a stop string is not shown");
        out += f.push("_end|> άλλο");
        check(out == "Γεια σου" && f.stopped() && f.flush().empty(), "stop string split over two tokens");
    }
    {
        StreamFilter f({"<|im_end|>"});
        std::string out = f.push("a <|im");
        out += f.push("possible");
        out += f.flush();
        check(out == "a <|impossible" && !f.stopped(), "false alarm is given back");
    }
    {
        StreamFilter f({""});
        check(f.push("x") == "x" && !f.stopped(), "empty stop strings are ignored");
    }
}

static std::string lower(const std::string & text) {
    std::string out;
    for (size_t i = 0; i < text.size();) {
        utf8_append(out, to_lower(utf8_next(text, i)));
    }
    return out;
}

static void letters() {
    const std::string mixed = "Ένα café, 3 €, Жизнь, 日本, 🧠!";
    std::string copy;
    for (size_t i = 0; i < mixed.size();) {
        utf8_append(copy, utf8_next(mixed, i));
    }
    check(copy == mixed, "every letter is written as it was read");
    size_t steps = 0;
    const std::string broken = "α\xCE \xFF\xE2\x82";
    for (size_t i = 0; i < broken.size(); ++steps) {
        utf8_next(broken, i);
    }
    check(steps == 6, "broken text is read to its end");
    check(lower("ΆΈΉΊΌΎΏ ΪΫ ΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡΣΤΥΦΧΨΩ") == "άέήίόύώ ϊϋ αβγδεζηθικλμνξοπρστυφχψω", "small Greek letters");
    check(lower("ÀÉÖ ŁŃŚŹŻ ĄĘ ŒŸ ƠƯ ẠỆ ЁЖ × ß") == "àéö łńśźż ąę œÿ ƠƯ ạệ ёж × ß", "small letters of other alphabets");
    const Letter a = letter_of(U'Ά');
    const Letter b = letter_of(U'α');
    check(a.upper && a.accent && a.plain == b.code && a.code != b.code && a.script == Script::Greek, "a letter with its stress mark");
    check(letter_of(U';').script == Script::None && letter_of(U'7').script == Script::Digit && letter_of(U'é').script == Script::Other &&
          letter_of(U'q').code != 0, "what is a letter and what is not");
}

// What it costs to write a text in these pieces.
static float price_of(const Lexicon & lexicon, const std::vector<std::string> & pieces) {
    Spelling s;
    float sum = 0;
    for (const std::string & piece : pieces) {
        sum += lexicon.write(s, Lexicon::letters(piece), {8, 2});
    }
    return sum + lexicon.finish(s, {8, 2});
}

static void names() {
    Lexicon lexicon;
    check(lexicon.empty() && !lexicon.knows("Ελένη"), "an empty dictionary knows nothing");
    lexicon.set_names({"Ελένη Παπα-Γιαννοπούλου", "", "Κώστας  (αδερφός)"});
    check(!lexicon.empty() && lexicon.knows("Ελένη") && lexicon.knows("Γιαννοπούλου") && lexicon.knows("Παπα") && lexicon.knows("Κώστας") &&
          lexicon.knows("αδερφός"), "names are words that exist");
    check(!lexicon.knows("Ελέν") && !lexicon.knows("Ελένης") && !lexicon.knows(""), "a part of a name is not the name");
    check(price_of(lexicon, {" Ε", "λέ", "νη", "."}) == 0, "a name costs nothing");
}

static void dictionary(const std::string & folder) {
    Lexicon lexicon;
    check(lexicon.add_file(folder + "/el-words.bin") && lexicon.add_file(folder + "/el-spoken.bin"), "the dictionaries open");
    check(!Lexicon().add_file(folder + "/el-words.txt"), "a missing dictionary is noticed");
    for (const char * word : {"άνθρωπος", "Άνθρωπος", "ανθρώπους", "ξαναπήγαμε", "πού", "που", "οκτώβριο", "άνθρωπός", "γραφείου", "στείλ", "γι", "απ", "κι"}) {
        check(lexicon.knows(word), (std::string("knows ") + word).c_str());
    }
    for (const char * word : {"ανθρωπίτηδες", "κραμπλιέται", "άνθρωποσ", "νερρό", "ανθρώ", "ξξ", "брат"}) {
        check(!lexicon.knows(word), (std::string("does not know ") + word).c_str());
    }
    check(price_of(lexicon, {"Γι'", " αυτό", " ήρθ", "αμε", " ως", " τις", " 5", " και", " 30", " του", " μηνός", "."}) == 0, "an ordinary sentence costs nothing");
    check(price_of(lexicon, {" ο", " άνθρω", "πός", " μου"}) == 0, "two stress marks on one word");
    check(price_of(lexicon, {" κραμ", "πλι", "έται"}) == 8 && price_of(lexicon, {" κραμ", "πλι", "έται", " και", " κραμπλιέται"}) == 16,
          "a word that does not exist is paid for once");
    check(price_of(lexicon, {" ανθρ", "ώ"}) == 8 && price_of(lexicon, {" ανθρ", "ώ", " ", "που"}) == 8, "so is half a word");
    check(price_of(lexicon, {" Κραμ", "πλι", "έτης"}) == 2, "it may be a name");
    check(price_of(lexicon, {" ΔΕΔΔΗΕ", ", ", "FM", " κ.", " 5ος"}) == 0, "short forms are left alone");
    check(price_of(lexicon, {" café", " Boston", " meeting"}) == 0, "so are other languages");
    check(price_of(lexicon, {" κompγιούτερ"}) == 8, "but not two alphabets in one word");
}

// What a model that writes these pieces says: wish tells what it would like to go on with, and how much.
struct Speaker {
    std::vector<std::string> pieces;
    std::function<std::vector<Candidate>(const std::string & text)> wish;
    std::vector<std::string> shown;  // piece by piece, as somebody would read it
    int undone = 0;

    std::string say(const Lexicon & known, bool rewind = true) {
        const auto piece = [&](int32_t token) { return token < 0 ? std::string("\n") : pieces[(size_t) token]; };
        Wording wording(known, piece, rewind);
        std::vector<int32_t> written;
        shown.clear();
        undone = 0;
        for (int steps = 0; steps < 50; ++steps) {
            std::string text;
            for (const int32_t token : written) {
                text += piece(token);
            }
            std::vector<Candidate> next = wish(text);
            const int back = wording.weigh(next);
            undone += back;
            written.resize(written.size() - (size_t) back);
            const Candidate best = *std::max_element(next.begin(), next.end(), [](const Candidate & a, const Candidate & b) { return a.logit < b.logit; });
            if (best.token < 0) {
                break;
            }
            written.push_back(best.token);
            shown.push_back(wording.write(best.token));
        }
        shown.push_back(wording.rest());
        std::string all;
        for (const std::string & text : shown) {
            all += text;
        }
        return all;
    }
};

static void wording(const std::string & folder) {
    Lexicon lexicon;
    lexicon.add_file(folder + "/el-words.bin");
    lexicon.add_file(folder + "/el-spoken.bin");
    const auto after = [](const std::string & text, const char * end) {
        const std::string e = end;
        return text.size() >= e.size() && text.compare(text.size() - e.size(), e.size(), e) == 0;
    };

    Speaker bought;
    bought.pieces = {"Έχουν", " πη", "στεί", " αγορ", "αστεί", "."};
    bought.wish = [&](const std::string & t) -> std::vector<Candidate> {
        if (t.empty()) return {{0, 9}};
        if (after(t, "Έχουν")) return {{1, 5}, {3, 4}, {5, -9}};
        if (after(t, " πη")) return {{2, 9}, {4, 0}, {5, -4}};
        if (after(t, " αγορ")) return {{4, 9}, {2, 0}};
        return {{after(t, ".") ? -1 : 5, 9}};
    };
    check(bought.say(lexicon) == "Έχουν αγοραστεί." && bought.undone == 1, "a word that cannot be ended is begun again");
    check(std::find(bought.shown.begin(), bought.shown.end(), " πη") == bought.shown.end() &&
          std::find(bought.shown.begin(), bought.shown.end(), " αγοραστεί.") != bought.shown.end(), "and nobody sees it before it is whole");
    check(bought.say(lexicon, false) == "Έχουν πηστεί.", "what cannot be taken back stays");
    check(bought.say(Lexicon()) == "Έχουν πηστεί.", "without a dictionary the model writes what it likes");
    lexicon.set_names({"Τα έχουν πηστεί, λέει."});
    check(bought.say(lexicon) == "Έχουν πηστεί." && bought.undone == 0, "a word that somebody said exists");
    lexicon.set_names({});

    Speaker warrant;
    warrant.pieces = {" εγγυη", "ητική", "τική", "."};
    warrant.wish = [&](const std::string & t) -> std::vector<Candidate> {
        if (t.empty()) return {{0, 9}, {3, 0}};
        if (after(t, " εγγυη")) return {{1, 5}, {2, 3}, {3, 0}};
        return {{after(t, ".") ? -1 : 3, 9}};
    };
    check(warrant.say(lexicon) == " εγγυητική." && warrant.undone == 0, "a slip in the middle of a word is put right on the spot");

    Speaker name;
    name.pieces = {"Ο", " Ζορμπ", "αλίκος", " άνθρω", "πος", "."};
    name.wish = [&](const std::string & t) -> std::vector<Candidate> {
        if (t.empty()) return {{0, 9}};
        if (after(t, "Ο")) return {{1, 9}, {3, 5}};
        if (after(t, " Ζορμπ")) return {{2, 9}, {5, 0}};
        if (after(t, " άνθρω")) return {{4, 9}};
        return {{after(t, ".") ? -1 : 5, 9}};
    };
    check(name.say(lexicon) == "Ο Ζορμπαλίκος.", "a name that the model is sure of stays, whoever it is");

    Speaker homer;
    homer.pieces = {"Μῆ", "νιν", " ἄει", "δε", " θεά"};
    homer.wish = [&](const std::string & t) -> std::vector<Candidate> {
        const char * so_far[] = {"Μῆ", "νιν", " ἄει", "δε", " θεά"};
        for (int i = 4; i >= 0; --i) {
            if (after(t, so_far[i])) return {{i == 4 ? -1 : i + 1, 9}, {4, 2}};
        }
        return {{0, 9}, {4, 5}};
    };
    check(homer.say(lexicon) == "Μῆνιν ἄειδε θεά" && homer.undone == 0, "Homer is no spelling mistake");

    Speaker halves;  // some models write a letter in two halves
    halves.pieces = {" κα", "\xCE", "\xBB\xCE", "\xBF\xCF", "\x8D", " and", " on"};
    halves.wish = [&](const std::string & t) -> std::vector<Candidate> {
        for (int i = 6; i >= 0; --i) {
            if (after(t, halves.pieces[(size_t) i].c_str())) return {{i == 6 ? -1 : i + 1, 9}, {0, 4}};
        }
        return {{0, 9}};
    };
    check(halves.say(lexicon) == " καλού and on" && halves.undone == 0, "a letter in two halves");
    check(halves.shown.size() > 6 && halves.shown[5] == " καλού and" && halves.shown[6] == " on", "other languages are shown at once");
}

int main(int argc, char ** argv) {
    alphabets();
    streaming();
    letters();
    names();
    if (argc > 1) {
        dictionary(argv[1]);
        wording(argv[1]);
    }
    std::printf(failures == 0 ? "all passed\n" : "%d failed\n", failures);
    return failures == 0 ? 0 : 1;
}
