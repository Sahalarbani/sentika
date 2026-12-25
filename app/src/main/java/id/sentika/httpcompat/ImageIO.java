package id.sentika.httpcompat;

import java.io.InputStream;

/** Pengganti javax.imageio.ImageIO; gambar profil tidak dipakai Sentika. */
public final class ImageIO {
    private ImageIO() {}

    public static BufferedImage read(InputStream input) {
        return new BufferedImage();
    }
}
