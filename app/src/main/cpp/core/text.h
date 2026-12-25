#pragma once

#include <string>
#include <vector>

namespace mneme {

// Length of the longest prefix of s that does not end in the middle of a
// UTF-8 character. One Greek letter is two bytes and models often emit them
// in two separate tokens.
size_t utf8_complete_prefix(const std::string & s);

// Turns raw token pieces into text that is safe to show: it never lets through
// half a character, a stop string or the beginning of one.
class StreamFilter {
public:
    explicit StreamFilter(std::vector<std::string> stops);

    std::string push(const std::string & piece);
    std::string flush();
    bool stopped() const { return stopped_; }

private:
    std::vector<std::string> stops_;
    std::string pending_;
    bool stopped_ = false;
};

} // namespace mneme
