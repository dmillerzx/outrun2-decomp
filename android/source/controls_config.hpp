#pragma once

#include <SDL_gamecontroller.h>
#include <SDL_keyboard.h>
#include <SDL_scancode.h>
#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <string>
#include <vector>

namespace outrun::android_runtime {

struct ControlsConfig {
    struct KeyBind {
        std::vector<SDL_Scancode> scancodes;
        std::uint64_t pad_bit{};
    };
    struct PadBind {
        SDL_GameControllerButton button{SDL_CONTROLLER_BUTTON_INVALID};
        std::uint64_t pad_bit{};
        bool face_button{};
    };

    std::vector<KeyBind> keys;
    std::vector<PadBind> pad_buttons;
    int stick_deadzone_pct{10};
    int trigger_threshold_pct{25};
    bool swap_sticks{false};
    bool invert_left_x{false};
    bool invert_left_y{false};
    std::string active_profile_path;

    static std::string trim(const std::string& s) {
        const auto a = s.find_first_not_of(" \t\r\n");
        if (a == std::string::npos) return {};
        return s.substr(a, s.find_last_not_of(" \t\r\n") - a + 1);
    }

    static std::string lower(std::string s) {
        for (char& c : s) {
            c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        }
        return s;
    }

    static std::string sanitize_profile_slug(const std::string& name) {
        std::string slug;
        bool last_us = false;
        for (char c : name) {
            const unsigned char uc = static_cast<unsigned char>(c);
            if (std::isalnum(uc)) {
                slug.push_back(static_cast<char>(std::tolower(uc)));
                last_us = false;
            } else if (!slug.empty() && !last_us) {
                slug.push_back('_');
                last_us = true;
            }
            if (slug.size() >= 48) break;
        }
        while (!slug.empty() && slug.back() == '_') slug.pop_back();
        return slug;
    }

    static std::string profile_path_for_pad(const std::string& base_path, const char* pad_name) {
        if (!pad_name || !*pad_name) return base_path;
        const std::string slug = sanitize_profile_slug(pad_name);
        if (slug.empty()) return base_path;
        const auto slash = base_path.find_last_of("/\\");
        const std::string dir = (slash == std::string::npos) ? std::string(".") : base_path.substr(0, slash);
        return dir + "/controls_" + slug + ".ini";
    }

    static std::vector<SDL_Scancode> parse_scancodes(const std::string& value) {
        std::vector<SDL_Scancode> out;
        std::size_t p = 0;
        while (p <= value.size()) {
            auto comma = value.find(',', p);
            if (comma == std::string::npos) comma = value.size();
            const std::string tok = trim(value.substr(p, comma - p));
            p = comma + 1;
            if (tok.empty()) continue;
            SDL_Scancode sc = SDL_GetScancodeFromName(tok.c_str());
            if (sc != SDL_SCANCODE_UNKNOWN) {
                out.push_back(sc);
            }
        }
        return out;
    }

    static const char* default_ini_text() {
        return "# OutRun 2006 Android keyboard and controller bindings\n"
               "# Edit values with SDL2 key names (comma-separated for alternates)\n"
               "# or SDL2 controller button names (a, b, x, y, leftshoulder, rightshoulder,\n"
               "# start, back, dpup, dpdown, dpleft, dpright, leftstick, rightstick).\n"
               "# Per-controller profiles use controls_<controller_name>.ini in this folder.\n"
               "# Delete this file to regenerate defaults.\n"
               "\n"
               "[keyboard]\n"
               "up = Up, W\n"
               "down = Down\n"
               "left = Left\n"
               "right = Right\n"
               "a = Z, C\n"
               "b = X, V\n"
               "x = A\n"
               "y = S\n"
               "l = Q, Left Shift\n"
               "r = E, Right Shift\n"
               "start = Return, Space\n"
               "select = Escape, Backspace\n"
               "\n"
               "[controller]\n"
               "a = a\n"
               "b = b\n"
               "x = x\n"
               "y = y\n"
               "l = leftshoulder\n"
               "r = rightshoulder\n"
               "start = start\n"
               "select = back\n"
               "up = dpup\n"
               "down = dpdown\n"
               "left = dpleft\n"
               "right = dpright\n"
               "stick_deadzone_pct = 10\n"
               "trigger_threshold_pct = 25\n"
               "swap_sticks = 0\n"
               "invert_left_x = 0\n"
               "invert_left_y = 0\n";
    }

    void init_defaults(std::uint64_t pad_a, std::uint64_t pad_b,
                       std::uint64_t pad_x, std::uint64_t pad_y,
                       std::uint64_t pad_l, std::uint64_t pad_r,
                       std::uint64_t pad_plus, std::uint64_t pad_minus,
                       std::uint64_t pad_up, std::uint64_t pad_down,
                       std::uint64_t pad_left, std::uint64_t pad_right) {
        keys = {
            {{SDL_SCANCODE_RETURN, SDL_SCANCODE_SPACE}, pad_plus},
            {{SDL_SCANCODE_ESCAPE, SDL_SCANCODE_BACKSPACE}, pad_minus},
            {{SDL_SCANCODE_Z, SDL_SCANCODE_C}, pad_a},
            {{SDL_SCANCODE_X, SDL_SCANCODE_V}, pad_b},
            {{SDL_SCANCODE_A}, pad_x},
            {{SDL_SCANCODE_S}, pad_y},
            {{SDL_SCANCODE_UP, SDL_SCANCODE_W}, pad_up},
            {{SDL_SCANCODE_DOWN}, pad_down},
            {{SDL_SCANCODE_LEFT}, pad_left},
            {{SDL_SCANCODE_RIGHT}, pad_right},
            {{SDL_SCANCODE_Q, SDL_SCANCODE_LSHIFT}, pad_l},
            {{SDL_SCANCODE_E, SDL_SCANCODE_RSHIFT}, pad_r},
        };
        pad_buttons = {
            {SDL_CONTROLLER_BUTTON_A, pad_a, true},
            {SDL_CONTROLLER_BUTTON_B, pad_b, true},
            {SDL_CONTROLLER_BUTTON_X, pad_x, true},
            {SDL_CONTROLLER_BUTTON_Y, pad_y, true},
            {SDL_CONTROLLER_BUTTON_LEFTSHOULDER, pad_l, false},
            {SDL_CONTROLLER_BUTTON_RIGHTSHOULDER, pad_r, false},
            {SDL_CONTROLLER_BUTTON_START, pad_plus, false},
            {SDL_CONTROLLER_BUTTON_BACK, pad_minus, false},
            {SDL_CONTROLLER_BUTTON_DPAD_UP, pad_up, false},
            {SDL_CONTROLLER_BUTTON_DPAD_DOWN, pad_down, false},
            {SDL_CONTROLLER_BUTTON_DPAD_LEFT, pad_left, false},
            {SDL_CONTROLLER_BUTTON_DPAD_RIGHT, pad_right, false},
        };
        stick_deadzone_pct = 10;
        trigger_threshold_pct = 25;
        swap_sticks = false;
        invert_left_x = false;
        invert_left_y = false;
    }

    static bool parse_bool(const std::string& v) {
        const std::string l = lower(trim(v));
        return l == "1" || l == "true" || l == "yes" || l == "on";
    }

    bool load_or_create(const std::string& base_path,
                        std::uint64_t pad_a, std::uint64_t pad_b,
                        std::uint64_t pad_x, std::uint64_t pad_y,
                        std::uint64_t pad_l, std::uint64_t pad_r,
                        std::uint64_t pad_plus, std::uint64_t pad_minus,
                        std::uint64_t pad_up, std::uint64_t pad_down,
                        std::uint64_t pad_left, std::uint64_t pad_right,
                        const char* pad_name = nullptr) {
        init_defaults(pad_a, pad_b, pad_x, pad_y, pad_l, pad_r,
                      pad_plus, pad_minus, pad_up, pad_down, pad_left, pad_right);

        std::string target_path = base_path;
        if (pad_name && *pad_name) {
            const std::string per_pad = profile_path_for_pad(base_path, pad_name);
            std::ifstream probe(per_pad);
            if (probe.is_open()) {
                target_path = per_pad;
            }
        }
        active_profile_path = target_path;

        std::ifstream in(target_path);
        if (!in.is_open()) {
            std::ofstream out(base_path, std::ios::binary | std::ios::trunc);
            if (out.is_open()) {
                out << default_ini_text();
            }
            active_profile_path = base_path;
            return false;
        }

        auto bit_for_name = [&](const std::string& name) -> std::uint64_t {
            if (name == "a") return pad_a;
            if (name == "b") return pad_b;
            if (name == "x") return pad_x;
            if (name == "y") return pad_y;
            if (name == "l") return pad_l;
            if (name == "r") return pad_r;
            if (name == "start") return pad_plus;
            if (name == "select") return pad_minus;
            if (name == "up") return pad_up;
            if (name == "down") return pad_down;
            if (name == "left") return pad_left;
            if (name == "right") return pad_right;
            return 0;
        };

        std::string section;
        std::string line;
        while (std::getline(in, line)) {
            const std::string t = trim(line);
            if (t.empty() || t[0] == '#' || t[0] == ';') continue;
            if (t.front() == '[' && t.back() == ']') {
                section = lower(trim(t.substr(1, t.size() - 2)));
                continue;
            }
            const auto eq = t.find('=');
            if (eq == std::string::npos) continue;
            const std::string k = lower(trim(t.substr(0, eq)));
            const std::string v = trim(t.substr(eq + 1));

            if (section == "keyboard") {
                const std::uint64_t bit = bit_for_name(k);
                if (!bit) continue;
                auto scs = parse_scancodes(v);
                if (scs.empty()) continue;
                for (auto& kb : keys) {
                    if (kb.pad_bit == bit) {
                        kb.scancodes = std::move(scs);
                        break;
                    }
                }
            } else if (section == "controller") {
                if (k == "stick_deadzone_pct") {
                    stick_deadzone_pct = std::clamp(std::atoi(v.c_str()), 0, 40);
                    continue;
                }
                if (k == "trigger_threshold_pct") {
                    trigger_threshold_pct = std::clamp(std::atoi(v.c_str()), 5, 90);
                    continue;
                }
                if (k == "swap_sticks") {
                    swap_sticks = parse_bool(v);
                    continue;
                }
                if (k == "invert_left_x") {
                    invert_left_x = parse_bool(v);
                    continue;
                }
                if (k == "invert_left_y") {
                    invert_left_y = parse_bool(v);
                    continue;
                }
                const std::uint64_t bit = bit_for_name(k);
                if (!bit) continue;
                const SDL_GameControllerButton btn = SDL_GameControllerGetButtonFromString(lower(v).c_str());
                if (btn == SDL_CONTROLLER_BUTTON_INVALID) continue;
                for (auto& pb : pad_buttons) {
                    if (pb.pad_bit == bit) {
                        pb.button = btn;
                        break;
                    }
                }
            }
        }
        return true;
    }

    std::uint64_t map_scancode(SDL_Scancode sc) const {
        std::uint64_t bits = 0;
        for (const auto& kb : keys) {
            for (SDL_Scancode s : kb.scancodes) {
                if (s == sc) {
                    bits |= kb.pad_bit;
                    break;
                }
            }
        }
        return bits;
    }

    int16_t deadzone_raw() const {
        return static_cast<int16_t>(std::clamp(stick_deadzone_pct, 0, 40) * 32767 / 100);
    }

    int16_t trigger_threshold_raw() const {
        return static_cast<int16_t>(std::clamp(trigger_threshold_pct, 5, 90) * 32767 / 100);
    }
};

} // namespace outrun::android_runtime
