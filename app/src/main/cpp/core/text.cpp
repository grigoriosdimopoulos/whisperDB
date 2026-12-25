#include "text.h"

#include <algorithm>

namespace mneme {

size_t utf8_complete_prefix(const std::string & s) {
    const size_t n = s.size();
    for (size_t back = 1; back <= 4 && back <= n; ++back) {
        const unsigned char c = static_cast<unsigned char>(s[n - back]);
        if ((c & 0xC0) == 0x80) {
            continue;  // continuation byte, keep looking for the lead byte
        }
        size_t need = 1;
        if ((c & 0xE0) == 0xC0) {
            need = 2;
        } else if ((c & 0xF0) == 0xE0) {
            need = 3;
        } else if ((c & 0xF8) == 0xF0) {
            need = 4;
        }
        return need > back ? n - back : n;
    }
    return n;
}

StreamFilter::StreamFilter(std::vector<std::string> stops) : stops_(std::move(stops)) {
    stops_.erase(std::remove_if(stops_.begin(), stops_.end(), [](const std::string & s) { return s.empty(); }),
                 stops_.end());
}

std::string StreamFilter::push(const std::string & piece) {
    if (stopped_) {
        return "";
    }
    pending_ += piece;

    size_t cut = std::string::npos;
    for (const auto & stop : stops_) {
        cut = std::min(cut, pending_.find(stop));
    }
    if (cut != std::string::npos) {
        stopped_ = true;
        std::string out = pending_.substr(0, cut);
        pending_.clear();
        return out;
    }

    // Hold back a tail that may still grow into a stop string.
    size_t hold = 0;
    for (const auto & stop : stops_) {
        const size_t max = std::min(stop.size() - 1, pending_.size());
        for (size_t len = max; len > hold; --len) {
            if (pending_.compare(pending_.size() - len, len, stop, 0, len) == 0) {
                hold = len;
                break;
            }
        }
    }
    std::string head = pending_.substr(0, pending_.size() - hold);
    head.resize(utf8_complete_prefix(head));
    pending_.erase(0, head.size());
    return head;
}

std::string StreamFilter::flush() {
    if (stopped_) {
        return "";
    }
    std::string out = pending_.substr(0, utf8_complete_prefix(pending_));
    pending_.clear();
    return out;
}

} // namespace mneme
