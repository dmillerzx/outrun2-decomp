// Regression checks tying controller pad mapping (game_host map_pad and
// DualSenseInput) directly to the car-select colour and music-random UI owners.
#include "input/dual_sense.hpp"
#include "platform/frontend_ui_resources.hpp"
#include "platform/native_runtime.hpp"
#include "runtime/game_host.hpp"
#include <cstdio>
#include <cstdlib>
#include <vector>

namespace rt = outrun::runtime;
namespace pf = outrun::platform;
namespace ps = outrun::ps5;

namespace {
unsigned g_checks = 0;
void require(bool ok, const char* msg) {
    ++g_checks;
    if (!ok) {
        std::fprintf(stderr, "pad_ui_regression FAIL: %s\n", msg);
        std::exit(1);
    }
}

void init_frontend_ui(pf::NativeRuntimeContext& c) {
    auto& st = c.event_function36;
    require(st.frontend_sprites.bind_timing(0x44u, std::vector<pf::FrontendSpriteTiming>(224, {52.0f, 60.0f})),
        "bind SUMO_FE sprite timing");
    require(st.frontend_sprites.bind_timing(0x2cu, std::vector<pf::FrontendSpriteTiming>(64, {52.0f, 60.0f})),
        "bind ETC sprite timing");
    pf::FrontendUiResources ui{st.frontend_sprites};
    unsigned action{};
    outrun::driving::Bytes obj(st.object.data(), st.object.size());
    require(ui.commands(0x442ac0u, obj.sub(0x51cu, st.object.size() - 0x51cu), nullptr, 0, st.frontend_ui_globals, action),
        "construct frontend command icons");
    st.frontend_effect = [](void*, unsigned) { return true; };
    st.music_play = [](void*, unsigned, unsigned, unsigned) { return true; };
    st.music_stop = [](void*, unsigned) { return true; };
    st.frontend_profiles.active.fill(0xffu);
    st.frontend_choice_timer = 1u;
}
} // namespace

int main() {
    // 1. Real GameHost bind_runtime -> map_pad AND DualSenseInput -> Car Select colour cycling & class toggle.
    {
        pf::NativeRuntimeContext c;
        init_frontend_ui(c);

        rt::GameHost host;
        rt::PadSnapshot live_pad{};
        host.read_pad = [&live_pad] { return live_pad; };
        rt::RuntimeBinding binding;
        require(rt::bind_runtime(host, c, binding), "bind_runtime attaches input sampler");
        c.mode_state.current = 10u;

        require(pf::native_car_select_virtual(c, 0x4c8de0u) == 1u, "construct car select");
        require(pf::native_car_select_virtual(c, 4u) == 1u, "init car select");
        auto& cs = c.event_function36.car_select;

        auto sample_switch_pad = [&](std::uint64_t held, std::uint64_t down) {
            live_pad = {true, held, down, 0u, {}, {}};
            binding.input.sample(binding.input.user, c.input_state);
            c.event_function36.frontend_input = c.input_state.frontend;
            ++c.event_function36.frontend_choice_timer;
            (void)pf::native_car_select_virtual(c, 8u);
        };

        sample_switch_pad(0u, 0u);
        const int colour0 = cs.menu.colours_68eca8[0];
        require(cs.fault == 0u, "car select idle frame has no fault");

        // Pressing PadX through map_pad must assert frontend device_held 0x10 and cycle colour + preview byte.
        sample_switch_pad(rt::PadX, rt::PadX);
        require((c.event_function36.frontend_input.device_held & 0x10u) != 0u,
            "map_pad maps PadX down to frontend device_held bit 0x10");
        const int colour1 = cs.menu.colours_68eca8[0];
        require(colour1 != colour0, "PadX press cycles unlocked car colour");
        require(cs.car_799d18[0x12] == std::uint8_t(colour1 + 1),
            "PadX colour change updates car preview colour byte");

        // Holding PadX must not repeat until released and pressed again.
        sample_switch_pad(rt::PadX, 0u);
        require((c.event_function36.frontend_input.device_held & 0x10u) == 0u,
            "holding PadX keeps device_held 0x10 one-shot per press");
        require(cs.menu.colours_68eca8[0] == colour1, "holding PadX does not skip colours");
        sample_switch_pad(0u, 0u);

        // Pressing Square through DualSenseInput must also map device_held 0x10 and cycle car colour.
        ps::DualSenseInput ds;
        c.input_state = ds.update({true, ps::Square}, c.mode_state.current);
        c.event_function36.frontend_input = c.input_state.frontend;
        require((c.event_function36.frontend_input.device_held & 0x10u) != 0u,
            "DualSenseInput maps Square down to frontend device_held bit 0x10");
        ++c.event_function36.frontend_choice_timer;
        (void)pf::native_car_select_virtual(c, 8u);
        const int colour2 = cs.menu.colours_68eca8[0];
        require(colour2 != colour1 && cs.car_799d18[0x12] == std::uint8_t(colour2 + 1),
            "DualSense Square cycles car colour and preview byte");

        // Pressing PadZR through map_pad must toggle the tuned/standard car class via device_held 0x2000.
        const int variant_before = cs.menu.variant_84b0e9;
        sample_switch_pad(rt::PadZR, rt::PadZR);
        require(cs.menu.variant_84b0e9 != variant_before, "PadZR toggles car class via device_held 0x2000");

        require(pf::native_car_select_virtual(c, 16u) == 0u || cs.fault == 0u, "car select suspend cleanly");
    }

    // 2. Real map_pad PadX and DualSenseInput Square -> Music Select Random (4536C0 bit 0x10).
    for (int backend = 0; backend < 2; ++backend) {
        pf::NativeRuntimeContext c;
        init_frontend_ui(c);
        c.mode_state.current = 10u;

        rt::GameHost host;
        rt::PadSnapshot live_pad{};
        host.read_pad = [&live_pad] { return live_pad; };
        rt::RuntimeBinding binding;
        require(rt::bind_runtime(host, c, binding), "bind_runtime for music select");
        ps::DualSenseInput ds;

        require(pf::native_music_virtual(c, 0x4c9a90u) == 1u, "construct music menu");
        require(pf::native_music_virtual(c, 4u) == 1u, "init music menu");

        // Advance sprites + music control until entry reveal (object +0x35) finishes.
        for (int f = 0; f < 64 && c.event_function36.music.object[0x35] != 0u; ++f) {
            if (backend == 0) {
                live_pad = {true, 0u, 0u, 0u, {}, {}};
                binding.input.sample(binding.input.user, c.input_state);
            } else {
                c.input_state = ds.update({true, 0u}, c.mode_state.current);
            }
            c.event_function36.frontend_input = c.input_state.frontend;
            c.event_function36.frontend_sprites.tick();
            ++c.event_function36.frontend_choice_timer;
            (void)pf::native_music_virtual(c, 8u);
        }
        require(c.event_function36.music.object[0x35] == 0u, "music reveal finishes cleanly");

        if (backend == 0) {
            live_pad = {true, rt::PadX, rt::PadX, 0u, {}, {}};
            binding.input.sample(binding.input.user, c.input_state);
        } else {
            c.input_state = ds.update({true, ps::Square}, c.mode_state.current);
        }
        c.event_function36.frontend_input = c.input_state.frontend;
        c.event_function36.frontend_sprites.tick();
        ++c.event_function36.frontend_choice_timer;
        (void)pf::native_music_virtual(c, 8u);
        require(c.event_function36.music.fault == 0u, "music select random has no fault");
        require(c.event_function36.music.object[0x34] == 1u,
            "PadX / Square triggers Music Select Random via device_held bit 0x10");
        // Next frame returns the stored action result (5 = advance after Random).
        if (backend == 0) {
            live_pad = {true, 0u, 0u, 0u, {}, {}};
            binding.input.sample(binding.input.user, c.input_state);
        } else {
            c.input_state = ds.update({true, 0u}, c.mode_state.current);
        }
        c.event_function36.frontend_input = c.input_state.frontend;
        c.event_function36.frontend_sprites.tick();
        ++c.event_function36.frontend_choice_timer;
        const auto res = pf::native_music_virtual(c, 8u);
        require(c.event_function36.music.fault == 0u && res == 5u,
            "Music Select returns advance action 5 after Random");
    }

    std::printf("pad_ui_regression: %u checks passed\n", g_checks);
    return 0;
}
