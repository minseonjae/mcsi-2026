package info.mcserver.owner;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * 배너 이미지 처리. 받은 파일을 그대로 저장하지 않고 다시 그려서 PNG 로 만든다
 * (사진 정보 같은 메타데이터와 이미지에 숨긴 다른 내용이 모두 빠진다).
 *
 * <ol>
 *   <li>1MB 이하, PNG·JPEG·GIF(첫 장면)만. 확장자나 Content-Type 이 아니라 파일 내용으로 판단한다</li>
 *   <li>전체를 풀기 전에 머리말의 가로·세로만 읽어 너무 큰 이미지(압축 폭탄)를 거절한다</li>
 *   <li>큰 이미지는 처음부터 줄여 가며 읽고(subsampling), 960x240 안으로 비율을 지켜 줄인다</li>
 * </ol>
 *
 * <p>WebP 는 자바 기본 라이브러리로 읽을 수 없어서 받지 않는다.
 */
public final class BannerImage {

    public static final int MAX_BYTES = 1024 * 1024;
    public static final int MAX_WIDTH = 960;
    public static final int MAX_HEIGHT = 240;
    /** 원본 한 변과 전체 픽셀 상한. 이보다 크면 읽지 않는다 */
    static final int MAX_SOURCE_SIDE = 8192;
    static final long MAX_SOURCE_PIXELS = 40_000_000L;
    private static final Set<String> FORMATS = Set.of("png", "jpeg", "gif");

    private BannerImage() {
    }

    /** @param etag PNG 내용의 SHA-256 앞 32자 (16진수) */
    public record Png(byte[] bytes, int width, int height, String etag) {
    }

    public static Png process(byte[] data) throws Rejected {
        if (data == null || data.length == 0) {
            throw new Rejected("이미지 파일을 골라 주세요.");
        }
        if (data.length > MAX_BYTES) {
            throw new Rejected("배너는 1MB 이하 파일만 올릴 수 있습니다.");
        }
        BufferedImage source = read(data);
        int[] size = fit(source.getWidth(), source.getHeight());
        BufferedImage out = resize(source, size[0], size[1]);
        byte[] png = encode(out);
        return new Png(png, out.getWidth(), out.getHeight(), etag(png));
    }

    /** 비율을 지켜 MAX_WIDTH x MAX_HEIGHT 안에 들어가는 크기 (작으면 그대로, 키우지 않음) */
    static int[] fit(int width, int height) {
        double scale = Math.min(1.0, Math.min((double) MAX_WIDTH / width, (double) MAX_HEIGHT / height));
        return new int[] {
                Math.clamp(Math.round(width * scale), 1, MAX_WIDTH),
                Math.clamp(Math.round(height * scale), 1, MAX_HEIGHT)};
    }

    private static BufferedImage read(byte[] data) throws Rejected {
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new Rejected("PNG, JPEG, GIF 이미지만 올릴 수 있습니다.");
            }
            ImageReader reader = readers.next();
            try {
                if (!FORMATS.contains(reader.getFormatName().toLowerCase(Locale.ROOT))) {
                    throw new Rejected("PNG, JPEG, GIF 이미지만 올릴 수 있습니다.");
                }
                reader.setInput(in, true, true); // 앞으로만 읽고 메타데이터는 읽지 않음
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > MAX_SOURCE_SIDE || h > MAX_SOURCE_SIDE || (long) w * h > MAX_SOURCE_PIXELS) {
                    throw new Rejected("이미지가 너무 큽니다. 가로·세로 " + MAX_SOURCE_SIDE + "px 이하로 올려 주세요.");
                }
                // 결과 크기의 2배 이상만 남기고 건너뛰며 읽는다 (큰 이미지도 메모리를 조금만 씀)
                int[] target = fit(w, h);
                int step = Math.max(1, Math.min(w / (target[0] * 2), h / (target[1] * 2)));
                ImageReadParam param = reader.getDefaultReadParam();
                if (step > 1) {
                    param.setSourceSubsampling(step, step, 0, 0);
                }
                BufferedImage image = reader.read(0, param); // GIF 는 첫 장면
                if (image == null) {
                    throw new Rejected("이미지를 읽을 수 없습니다.");
                }
                return image;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            // 깨진 파일, CMYK JPEG 처럼 읽을 수 없는 형식
            throw new Rejected("이미지를 읽을 수 없습니다. 다른 PNG, JPEG, GIF 파일로 올려 주세요.");
        }
    }

    /** 반씩 줄여 가다 마지막에 정확한 크기로 (한 번에 크게 줄이면 거칠어짐). 줄일 필요가 없어도 새로 그린다 */
    static BufferedImage resize(BufferedImage source, int width, int height) {
        int type = source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage current = source;
        int w = source.getWidth();
        int h = source.getHeight();
        do {
            w = w / 2 >= width ? w / 2 : width;
            h = h / 2 >= height ? h / 2 : height;
            BufferedImage next = new BufferedImage(w, h, type);
            Graphics2D g = next.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.drawImage(current, 0, 0, w, h, null);
            } finally {
                g.dispose();
            }
            current = next;
        } while (w != width || h != height);
        return current;
    }

    private static byte[] encode(BufferedImage image) throws Rejected {
        var bytes = new ByteArrayOutputStream();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(image, "png", out)) {
                throw new Rejected("이미지를 저장하지 못했습니다.");
            }
        } catch (IOException e) {
            throw new Rejected("이미지를 저장하지 못했습니다.");
        }
        return bytes.toByteArray();
    }

    static String etag(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
