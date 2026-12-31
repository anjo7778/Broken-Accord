import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import javax.imageio.ImageIO;

/** Show movement captures in hosted logs. Keep the lossless originals for review. */
public final class MovementPreview {
    public static void main(String[] args) throws Exception {
        String profile = System.getenv("BA_PLAYER_MOVEMENT");
        if (!"true".equals(System.getenv("GITHUB_ACTIONS"))
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !"Linux".equals(System.getenv("RUNNER_OS"))
                || !("base".equals(profile) || "movement".equals(profile)))
            throw new IllegalStateException("Expected a hosted player movement job");
        Path folder = Path.of("evidence", "player-movement-" + profile, "frames");
        if (!folder.toRealPath().equals(folder.toAbsolutePath()))
            throw new IllegalStateException("Expected original frame directory");
        ImageIO.setUseCache(false);
        try (var files = Files.list(folder)) {
            for (Path path : files.sorted().toList()) {
                String name = path.getFileName().toString();
                if (!name.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*[.]png")
                        || Files.isSymbolicLink(path) || !Files.isRegularFile(path))
                    throw new IllegalStateException("Unexpected frame entry");
                BufferedImage original = ImageIO.read(path.toFile());
                if (original == null || original.getWidth() != 1280 || original.getHeight() != 720)
                    throw new IllegalStateException("Expected a decoded 1280x720 screenshot");
                BufferedImage view = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB);
                var pen = view.createGraphics();
                try {
                    pen.drawImage(original, 0, 0, 640, 360, null);
                } finally {
                    pen.dispose();
                }
                var data = new ByteArrayOutputStream();
                if (!ImageIO.write(view, "jpeg", data)) throw new IllegalStateException("No JPEG writer");
                System.out.println("BA_MOVEMENT_FRAME " + name + " "
                        + Base64.getEncoder().encodeToString(data.toByteArray()));
            }
        }
    }
}
