import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;

/** Pixel diff of two screenshot folders: java bench/Diff.java bench-results/shots/vanilla bench-results/shots/vesuvian */
public class Diff {
	public static void main(String[] a) throws Exception {
		File x = new File(a[0]), y = new File(a[1]), out = new File(x.getParentFile(), "diff-" + x.getName() + "-" + y.getName());
		out.mkdirs();
		File[] files = x.listFiles((d, n) -> n.endsWith(".png"));
		Arrays.sort(files);
		for (File f : files) {
			File g = new File(y, f.getName());
			if (!g.exists()) continue;
			BufferedImage p = ImageIO.read(f), q = ImageIO.read(g);
			if (p.getWidth() != q.getWidth() || p.getHeight() != q.getHeight()) {
				System.out.println(f.getName() + " sizes differ");
				continue;
			}
			int w = p.getWidth(), h = p.getHeight(), max = 0;
			long[] hist = new long[256];
			BufferedImage d = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
			for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) {
				int u = p.getRGB(i, j), v = q.getRGB(i, j), m = 0;
				for (int s = 0; s < 24; s += 8) m = Math.max(m, Math.abs((u >> s & 255) - (v >> s & 255)));
				hist[m]++;
				max = Math.max(max, m);
				d.setRGB(i, j, Math.min(255, m * 8) * 0x010101);
			}
			double n = w * (double) h;
			long over = 0;
			for (int i = 17; i < 256; i++) over += hist[i];
			System.out.printf("%-18s identical %6.2f%%  within 2 %6.2f%%  over 16 %7.3f%%  max %d%n", f.getName(), 100 * hist[0] / n,
					100 * (hist[0] + hist[1] + hist[2]) / n, 100 * over / n, max);
			ImageIO.write(d, "png", new File(out, f.getName()));
		}
	}
}
