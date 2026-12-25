// Tests of the streaming text filter. Exit code 0 = all passed.
#include "text.h"

#include <cstdio>
#include <string>

using mneme::StreamFilter;
using mneme::utf8_complete_prefix;

static int failures = 0;

static void check(bool ok, const char * what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    failures += ok ? 0 : 1;
}

int main() {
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
    return failures == 0 ? 0 : 1;
}
