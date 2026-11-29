#pragma once

#include <cstdint>

namespace qnnvit {

constexpr int kPatch = 14;
constexpr int kPatches = 1024;
constexpr int kLinearW = kPatches * kPatch;
constexpr int kCanvasRows = kPatches / 4;

int init(const char * skel_dir, const char * context_binary, int arch);
bool runtime_available();
bool ready();
void shutdown();
int encode_rgba(const uint8_t * rgba, int pos_w, int pos_h);
const float * take_pending(int * n_tokens);

}  // namespace qnnvit
