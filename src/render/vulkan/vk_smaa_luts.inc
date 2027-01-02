// MIT-licensed iryoku/smaa 1x precomputed lookup tables (AreaTex 160x560 RG8,
// SearchTex 64x16 R8) adapted from switch/shaders/third_party/{AreaTex,SearchTex}.h.
// Copyright (C) 2013 Jorge Jimenez, Jose I. Echevarria, Belen Masia,
// Fernando Navarro, Diego Gutierrez (see switch/shaders/third_party/SMAA-LICENSE.txt).
namespace smaa_luts {
#include "../../../switch/shaders/third_party/AreaTex.h"
#include "../../../switch/shaders/third_party/SearchTex.h"

inline constexpr unsigned AreaWidth = AREATEX_WIDTH;
inline constexpr unsigned AreaHeight = AREATEX_HEIGHT;
inline constexpr unsigned SearchWidth = SEARCHTEX_WIDTH;
inline constexpr unsigned SearchHeight = SEARCHTEX_HEIGHT;

inline std::vector<std::uint8_t> area_rgba8() {
    static_assert(sizeof(areaTexBytes) == std::size_t(AREATEX_WIDTH) * AREATEX_HEIGHT * 2u, "Unexpected SMAA AreaTex size");
    std::vector<std::uint8_t> out(std::size_t(AREATEX_WIDTH) * AREATEX_HEIGHT * 4u);
    for (std::size_t i = 0; i < std::size_t(AREATEX_WIDTH) * AREATEX_HEIGHT; ++i) {
        out[i * 4u + 0u] = areaTexBytes[i * 2u + 0u];
        out[i * 4u + 1u] = areaTexBytes[i * 2u + 1u];
        out[i * 4u + 2u] = 0u;
        out[i * 4u + 3u] = 255u;
    }
    return out;
}

inline std::vector<std::uint8_t> search_rgba8() {
    static_assert(sizeof(searchTexBytes) == std::size_t(SEARCHTEX_WIDTH) * SEARCHTEX_HEIGHT, "Unexpected SMAA SearchTex size");
    std::vector<std::uint8_t> out(std::size_t(SEARCHTEX_WIDTH) * SEARCHTEX_HEIGHT * 4u);
    for (std::size_t i = 0; i < std::size_t(SEARCHTEX_WIDTH) * SEARCHTEX_HEIGHT; ++i) {
        out[i * 4u + 0u] = searchTexBytes[i];
        out[i * 4u + 1u] = 0u;
        out[i * 4u + 2u] = 0u;
        out[i * 4u + 3u] = 255u;
    }
    return out;
}
} // namespace smaa_luts
