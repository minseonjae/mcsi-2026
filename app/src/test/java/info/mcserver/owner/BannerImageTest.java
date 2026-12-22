package info.mcserver.owner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

class BannerImageTest {

    @Test
    void wideImageIsShrunkToFitAndKeepsItsShape() throws Exception {
        var png = BannerImage.process(encode(image(2000, 500, BufferedImage.TYPE_INT_RGB), "png"));
        assertThat(png.width()).isEqualTo(960);
        assertThat(png.height()).isEqualTo(240);
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(png.bytes()));
        assertThat(back.getWidth()).isEqualTo(960);
        assertThat(back.getHeight()).isEqualTo(240);
        // 왼쪽 위는 빨강, 오른쪽 아래는 파랑 그대로
        assertThat(new Color(back.getRGB(5, 5))).isEqualTo(Color.RED);
        assertThat(new Color(back.getRGB(950, 235))).isEqualTo(Color.BLUE);
    }

    @Test
    void tallAndSmallImagesAreNotStretched() throws Exception {
        var tall = BannerImage.process(encode(image(300, 1200, BufferedImage.TYPE_INT_RGB), "jpg"));
        assertThat(tall.width()).isEqualTo(60);
        assertThat(tall.height()).isEqualTo(240);
        var small = BannerImage.process(encode(image(320, 80, BufferedImage.TYPE_INT_ARGB), "png"));
        assertThat(small.width()).isEqualTo(320);
        assertThat(small.height()).isEqualTo(80);
    }

    @Test
    void bigSourceIsReadWithSubsampling() throws Exception {
        // 6000x1500 단색에 가까운 이미지 (압축이 잘 돼 1MB 안)
        var png = BannerImage.process(encode(image(6000, 1500, BufferedImage.TYPE_INT_RGB), "png"));
        assertThat(png.width()).isEqualTo(960);
        assertThat(png.height()).isEqualTo(240);
    }

    @Test
    void gifUsesTheFirstFrameAndKeepsTransparency() throws Exception {
        var gif = BannerImage.process(encode(image(100, 50, BufferedImage.TYPE_INT_ARGB), "gif"));
        assertThat(gif.width()).isEqualTo(100);
        assertThat(ImageIO.read(new ByteArrayInputStream(gif.bytes()))).isNotNull();
    }

    @Test
    void outputIsAFreshPngWithoutTheOriginalMetadata() throws Exception {
        byte[] source = withTextChunk(encode(image(200, 50, BufferedImage.TYPE_INT_RGB), "png"), "GPS 37.5,127.0");
        assertThat(new String(source, StandardCharsets.ISO_8859_1)).contains("GPS 37.5,127.0");
        var png = BannerImage.process(source);
        assertThat(new String(png.bytes(), StandardCharsets.ISO_8859_1)).doesNotContain("GPS").doesNotContain("tEXt");
        assertThat(png.bytes()).startsWith(0x89, 'P', 'N', 'G');
        assertThat(png.etag()).hasSize(32).isEqualTo(BannerImage.etag(png.bytes()));
    }

    @Test
    void rejectsNonImagesOtherFormatsAndBigFiles() throws Exception {
        assertThatThrownBy(() -> BannerImage.process(null)).isInstanceOf(Rejected.class).hasMessageContaining("골라");
        assertThatThrownBy(() -> BannerImage.process(new byte[0])).isInstanceOf(Rejected.class);
        assertThatThrownBy(() -> BannerImage.process("<svg onload=alert(1)>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Rejected.class).hasMessageContaining("PNG, JPEG, GIF");
        assertThatThrownBy(() -> BannerImage.process(encode(image(10, 10, BufferedImage.TYPE_INT_RGB), "bmp")))
                .isInstanceOf(Rejected.class).hasMessageContaining("PNG, JPEG, GIF");
        assertThatThrownBy(() -> BannerImage.process(new byte[BannerImage.MAX_BYTES + 1]))
                .isInstanceOf(Rejected.class).hasMessageContaining("1MB");
        // PNG 머리말만 있고 내용이 깨진 파일
        byte[] good = encode(image(50, 50, BufferedImage.TYPE_INT_RGB), "png");
        byte[] broken = java.util.Arrays.copyOf(good, 40);
        assertThatThrownBy(() -> BannerImage.process(broken)).isInstanceOf(Rejected.class)
                .hasMessageContaining("읽을 수 없습니다");
    }

    @Test
    void hugeDimensionsAreRejectedBeforeDecoding() throws Exception {
        // 머리말에 20000x20000 이라고 적힌 작은 파일 (모두 풀면 1.6GB)
        byte[] bomb = withSize(encode(image(1, 1, BufferedImage.TYPE_INT_RGB), "png"), 20000, 20000);
        assertThat(bomb.length).isLessThan(1000);
        assertThatThrownBy(() -> BannerImage.process(bomb)).isInstanceOf(Rejected.class)
                .hasMessageContaining("너무 큽니다");
        byte[] manyPixels = withSize(encode(image(1, 1, BufferedImage.TYPE_INT_RGB), "png"), 8000, 8000);
        assertThatThrownBy(() -> BannerImage.process(manyPixels)).isInstanceOf(Rejected.class)
                .hasMessageContaining("너무 큽니다");
    }

    @Test
    void fitNeverEnlarges() {
        assertThat(BannerImage.fit(960, 240)).containsExactly(960, 240);
        assertThat(BannerImage.fit(1920, 240)).containsExactly(960, 120);
        assertThat(BannerImage.fit(10, 10)).containsExactly(10, 10);
        assertThat(BannerImage.fit(5000, 1)).containsExactly(960, 1);
    }

    // ---------------------------------------------------------------- 도우미

    /** 왼쪽 반은 빨강, 오른쪽 반은 파랑 */
    private static BufferedImage image(int w, int h, int type) {
        var img = new BufferedImage(w, h, type);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, w / 2, h);
        g.setColor(Color.BLUE);
        g.fillRect(w / 2, 0, w - w / 2, h);
        g.dispose();
        return img;
    }

    private static byte[] encode(BufferedImage img, String format) throws IOException {
        var out = new ByteArrayOutputStream();
        if ("jpg".equals(format) || "bmp".equals(format)) {
            var rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            rgb.createGraphics().drawImage(img, 0, 0, null);
            img = rgb;
        }
        assertThat(ImageIO.write(img, format, out)).isTrue();
        return out.toByteArray();
    }

    /** IHDR 바로 뒤에 tEXt 청크를 끼워 넣는다 */
    private static byte[] withTextChunk(byte[] png, String text) {
        int afterIhdr = 8 + 4 + 4 + 13 + 4;
        byte[] data = ("Comment\0" + text).getBytes(StandardCharsets.ISO_8859_1);
        byte[] chunk = chunk("tEXt", data);
        var out = ByteBuffer.allocate(png.length + chunk.length);
        out.put(png, 0, afterIhdr).put(chunk).put(png, afterIhdr, png.length - afterIhdr);
        return out.array();
    }

    /** IHDR 의 가로·세로만 바꾼다 (CRC 도 다시 계산) */
    private static byte[] withSize(byte[] png, int w, int h) {
        byte[] copy = png.clone();
        var buf = ByteBuffer.wrap(copy);
        buf.putInt(16, w).putInt(20, h);
        var crc = new CRC32();
        crc.update(copy, 12, 4 + 13);
        buf.putInt(12 + 4 + 13, (int) crc.getValue());
        return copy;
    }

    private static byte[] chunk(String type, byte[] data) {
        var buf = ByteBuffer.allocate(4 + 4 + data.length + 4);
        buf.putInt(data.length).put(type.getBytes(StandardCharsets.ISO_8859_1)).put(data);
        var crc = new CRC32();
        crc.update(buf.array(), 4, 4 + data.length);
        buf.putInt((int) crc.getValue());
        return buf.array();
    }
}
