// Included in namespace rawstudio, in place of the Android Bitmap adapter.
class BitmapFrame {
public:
    const uint8_t* bytes;
    int width, height;
    bool has_alpha;
    bool premultiplied;
    static constexpr bool scene_referred = false;
    Pixel pixel(int x, int y) const {
        const uint8_t* p=bytes+4*(size_t(y)*width+x);
        return working_pixel({p[0]/255.f,p[1]/255.f,p[2]/255.f},has_alpha?p[3]/255.f:1.f,premultiplied);
    }
};
