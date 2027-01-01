import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.HashSet;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;

/** Run only on the isolated client evidence. No claim about design quality or gameplay. */
class GreeneReview {
    private static final String[] labels="city".equals(System.getenv("BA_GREENE_LAYOUT"))?new String[]{
        "City overview","North cross street","South cross street","Greene","Gardens","Lofts",
        "Offices","Workshops","Market","Depot","Studios","Retail"
    }:new String[]{
        "Broome overview","62 Greene facade","West elevations",
        "Northbound","62 Greene entrance","Ground floor",
        "Street perspective","Southbound","West storefront",
        "Upper loft","66 Greene narrow lot","Midblock skyline"
    };
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]);
        var frames=Files.readAllLines(dir.resolve("steps.log")).stream()
                .filter(line->line.startsWith("GREENE_FRAME ")).toList();
        if(frames.size()!=labels.length) throw new IllegalStateException("Frame count "+frames.size());
        var sheet=new BufferedImage(1440,1568,BufferedImage.TYPE_INT_RGB);
        var g=sheet.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setFont(new Font("SansSerif",Font.BOLD,17));
        var seen=new HashSet<Long>();
        for(int i=0;i<labels.length;i++){
            if(!frames.get(i).startsWith("GREENE_FRAME index="+i+" "))
                throw new IllegalStateException("Frame order "+i);
            var image=ImageIO.read(dir.resolve("walk-"+i+".png").toFile());
            if(image==null||image.getWidth()!=1280||image.getHeight()!=960)
                throw new IllegalStateException("Invalid capture "+i);
            var crc=new CRC32();
            var colors=new HashSet<Integer>();
            int dark=0;
            for(int y=0;y<960;y+=4) for(int x=0;x<1280;x+=4){
                int rgb=image.getRGB(x,y);
                crc.update(rgb>>16);
                crc.update(rgb>>8);
                crc.update(rgb);
                colors.add(rgb);
                if((rgb&0xf0f0f0)==0) dark++;
            }
            if(!seen.add(crc.getValue())||colors.size()<64||dark>75000)
                throw new IllegalStateException("Repeated or blank frame "+i);
            int x=i%3*480, y=i/3*392;
            g.drawImage(image,x,y,480,360,null);
            g.setColor(Color.WHITE);
            g.drawString(i+"   "+labels[i],x+10,y+382);
            System.out.printf("GREENE_IMAGE index=%d colors=%d dark=%d crc=%08x%n",i,colors.size(),dark,crc.getValue());
        }
        g.dispose();
        if(!ImageIO.write(sheet,"png",dir.resolve("overview.png").toFile()))
            throw new IllegalStateException("Contact sheet write failed");
        System.out.println("GREENE_CAPTURE frames=12 review=pending");
    }
}
