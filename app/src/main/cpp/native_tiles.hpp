#pragma once

#include "encode.hpp"
#include <cerrno>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace rawstudio {

struct TileRasterHeader {
    uint32_t version, width, height, flags;
};
using TilePixel = std::array<float, 4>;
static_assert(sizeof(TileRasterHeader) == 16 && sizeof(TilePixel) == 16);

template<class Frame, class Cancelled>
void write_tile_raster(const Frame& frame, const char* path, Cancelled cancelled) {
    using File = std::unique_ptr<FILE, decltype(&fclose)>;
    File output(std::fopen(path, "wb"), fclose);
    if (!output) throw std::runtime_error("无法创建原图细节缓存");
    const TileRasterHeader header{1, uint32_t(frame.width), uint32_t(frame.height),
        (frame.has_alpha ? 1u : 0u) | (frame.scene_referred ? 2u : 0u)};
    if (std::fwrite(&header, sizeof(header), 1, output.get()) != 1)
        throw std::runtime_error("无法写入原图缓存");
    std::vector<TilePixel> row(frame.width);
    for (int y = 0; y < frame.height; ++y) {
        if ((y & 31) == 0 && cancelled()) return;
        for (int x = 0; x < frame.width; ++x) {
            const auto p = frame.pixel(x, y);
            row[x] = {p.rgb[0], p.rgb[1], p.rgb[2], p.alpha};
        }
        if (std::fwrite(row.data(), sizeof(TilePixel), row.size(), output.get()) != row.size())
            throw std::runtime_error("原图缓存写入失败或空间不足");
    }
    if (std::fflush(output.get()) != 0) throw std::runtime_error("原图缓存写入失败");
}

class MappedTileRaster {
public:
    explicit MappedTileRaster(const char* path) {
        const int fd = open(path, O_RDONLY | O_CLOEXEC);
        if (fd < 0) throw std::runtime_error("无法打开原图细节缓存");
        struct stat size{};
        TileRasterHeader header{};
        const bool valid = fstat(fd, &size) == 0 && read(fd, &header, sizeof(header)) == sizeof(header);
        const auto pixels = uint64_t(header.width) * header.height;
        if (!valid || header.version != 1 || !pixels || pixels > max_pixels ||
            size.st_size != off_t(sizeof(header) + pixels * sizeof(TilePixel))) {
            close(fd);
            throw std::runtime_error("原图细节缓存不完整");
        }
        length_ = size_t(size.st_size);
        address_ = mmap(nullptr, length_, PROT_READ, MAP_PRIVATE, fd, 0);
        close(fd);
        if (address_ == MAP_FAILED) throw std::runtime_error("无法映射原图细节缓存");
        width = header.width;
        height = header.height;
        has_alpha = (header.flags & 1u) != 0;
        scene_referred = (header.flags & 2u) != 0;
        pixels_ = reinterpret_cast<const TilePixel*>(static_cast<const char*>(address_) + sizeof(header));
    }
    ~MappedTileRaster() { munmap(address_, length_); }
    MappedTileRaster(const MappedTileRaster&) = delete;
    MappedTileRaster& operator=(const MappedTileRaster&) = delete;

    Pixel pixel(int x, int y) const {
        const auto& p = pixels_[size_t(y) * width + x];
        return {{p[0], p[1], p[2]}, p[3]};
    }

    int width{}, height{};
    bool has_alpha{}, scene_referred{};

private:
    size_t length_{};
    void* address_{};
    const TilePixel* pixels_{};
};

} // namespace rawstudio
