import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.Base64;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/** Read originals only on the hosted runner. Never alter evidence files or publish the game archive. */
public final class PlayerReview {
    private static final Pattern BODY = Pattern.compile("body[123]-([0-9]{2})-([0-9]{1,4})-([0-9]{1,3})[.]png");

    public static void main(String[] args) throws Exception {
        if (!"true".equals(System.getenv("GITHUB_ACTIONS")) || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !"1".equals(System.getenv("BA_PLAYER_DEMO"))) throw new IllegalStateException();
        try (var files = Files.list(Path.of(args[0]))) {
            for (var path : files.sorted().toList()) {
                var name = path.getFileName().toString();
                var body = BODY.matcher(name);
                if (!(body.matches() || name.matches("(setup|deploy|hud)[.]png")) || Files.isSymbolicLink(path))
                    throw new IllegalStateException();
                var image = ImageIO.read(path.toFile());
                if (image == null || image.getWidth() != 1280 || image.getHeight() != 720)
                    throw new IllegalStateException("Expected 1280x720");
                if (body.matches()) {
                    int x = Math.clamp(Integer.parseInt(body.group(2)) - 170, 0, 1280 - 340);
                    int y = Math.clamp(Integer.parseInt(body.group(3)) - 100, 0, 720 - 260);
                    preview("DETAIL", name, image.getSubimage(x, y, 340, 260), 340, 260);
                    int index = Integer.parseInt(body.group(1));
                    if (!(index == 0 || index == 5 || index == 10)) continue;
                }
                preview("VIEW", name, image, 640, 360);
            }
        }
    }

    private static void preview(String kind, String name, BufferedImage source, int w, int h) throws Exception {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(source, 0, 0, w, h, null);
        } finally { g.dispose(); }
        var out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "jpeg", out)) throw new IllegalStateException();
        System.out.println("BA_PLAYER_" + kind + " " + name + " " + Base64.getEncoder().encodeToString(out.toByteArray()));
    }
}
