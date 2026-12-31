import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import javax.imageio.ImageIO;

/** Small hosted review copies, including completed views when a later camera position fails. */
public final class CityViews {
    public static void main(String[] args) throws Exception {
        if (args.length != 0 || !"true".equals(System.getenv("GITHUB_ACTIONS"))
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !"cityworld".equals(System.getenv("GITHUB_JOB"))
                || !"true".equals(System.getenv("BA_CITYWORLD"))) {
            throw new IllegalStateException("Hosted discovery only");
        }
        Path root = Path.of("evidence/cityworld/frames").toAbsolutePath();
        if (!root.toRealPath().equals(root)) throw new IllegalStateException("Unexpected frame path");
        ImageIO.setUseCache(false);
        try (var paths = Files.list(root)) {
            for (Path path : paths.sorted().toList()) {
                String name = path.getFileName().toString();
                if (!name.matches("city-(FIRST|RECOVERY|CONTROL)-(spawn|overhead|s[12]-(objective|(NATO|EDC)-[12]-[0-5]))[.]png")
                        || Files.isSymbolicLink(path) || !Files.isRegularFile(path) || Files.size(path) > 8388608)
                    throw new IllegalStateException("Unexpected city frame");
                BufferedImage image = ImageIO.read(path.toFile());
                if (image == null || image.getWidth() != 1280 || image.getHeight() != 720)
                    throw new IllegalStateException("Unexpected dimensions for " + name);
                var preview = new BufferedImage(480, 270, BufferedImage.TYPE_INT_RGB);
                var g = preview.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(image, 0, 0, 480, 270, null);
                } finally {
                    g.dispose();
                }
                var bytes = new ByteArrayOutputStream();
                if (!ImageIO.write(preview, "jpg", bytes)) throw new IllegalStateException("Missing JPEG writer");
                System.out.println("BA_CITY_VIEW " + name + " " + Base64.getEncoder().encodeToString(bytes.toByteArray()));
            }
        }
    }
}
