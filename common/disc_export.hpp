// Sonic Heroes Recomp - disc export.
// Reads the user's own disc image (ISO / nkit.iso / GCM / RVZ / WIA / CISO / GCZ / WBFS)
// and exports it to a plain directory tree:  <out>/sys/{boot.bin,bi2.bin,apploader.img,
// fst.bin,main.dol}  and  <out>/files/...   Nothing from the game ships with the program.
#pragma once

#include <cstdint>
#include <filesystem>
#include <functional>
#include <string>

namespace heroes {

// File name of a disc entry on disk. The disc stores names in Shift-JIS; ASCII names are kept as they
// are and every other byte (and '%') is written as %XX. The exporter and the runtime both use this, so
// they always agree on the file names (a name converted differently on each side was not found).
std::string DiscFileName(const std::string& raw_name);

struct DiscInfo {
    std::string game_id;     // e.g. "G9SE8P"
    std::string title;
    uint8_t disc_version = 0;
};

// Progress callback: (files_done, files_total, current_path). Return false to cancel.
using ExportProgress = std::function<bool(uint32_t, uint32_t, const std::string&)>;

bool ReadDiscInfo(const std::filesystem::path& image, DiscInfo* info, std::string* error);

bool ExportDisc(const std::filesystem::path& image, const std::filesystem::path& out_dir,
                const std::string& required_id, const ExportProgress& progress,
                std::string* error);

}  // namespace heroes
