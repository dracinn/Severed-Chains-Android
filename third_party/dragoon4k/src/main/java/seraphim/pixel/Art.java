package seraphim.pixel;
import android.graphics.Bitmap; import android.graphics.BitmapFactory;
import android.os.Environment;
import android.util.Log;
import legend.core.renderer.*;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.*;
import java.nio.file.*;
import java.util.zip.*;
public final class Art {
    public static final Path ROOT = new File(Environment.getExternalStoragePublicDirectory(
        Environment.DIRECTORY_DOCUMENTS),"Severed Chains/Dragoon4K").toPath();
    static { Log.i("Dragoon4K", "Texture folder "+ROOT+" accessible="+Files.isDirectory(ROOT)); }
    // Only data entries are read. Never put external archives on the class path.
    public static InputStream open(Class<?> owner,String pack,String key) {
        if(!key.endsWith(".png")) return owner.getResourceAsStream(key);
        String path=key.startsWith("/") ? key.substring(1) : owner.getPackage().getName().replace('.','/')+"/"+key;
        try(ZipFile zip=new ZipFile(ROOT.resolve("Packs/"+pack+".zip").toFile())){
            ZipEntry e=zip.getEntry(path);
            if(e==null || e.getSize()<1 || e.getSize()>128L*1024*1024) throw new IOException(path);
            try(InputStream in=zip.getInputStream(e)){
                byte[] raw=new byte[(int)e.getSize()];
                new DataInputStream(in).readFully(raw);
                return new ByteArrayInputStream(raw){
                    public byte[] readAllBytes(){if(pos!=0)return super.readAllBytes();pos=count;return buf;}
                };
            }
        }catch(IOException | RuntimeException ex){Log.w("Dragoon4K","Missing "+pack+"/"+path,ex);return null;}
    }
    // Android's normal bitmap decode premultiplies alpha. Preserve straight RGBA for cutouts.
    private static ByteBuffer staging;
    public static void pixels(TextureBuilder b, ByteBuffer source){
        byte[] bytes;
        if(source.hasArray() && source.arrayOffset()==0 && source.remaining()==source.array().length) bytes=source.array();
        else {bytes=new byte[source.remaining()];source.get(bytes);}
        BitmapFactory.Options o=new BitmapFactory.Options();
        o.inScaled=false; o.inPremultiplied=false; o.inPreferredConfig=Bitmap.Config.ARGB_8888;
        o.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        int w=o.outWidth,h=o.outHeight;
        if(w<1||h<1||w>16384||h>16384||(long)w*h>33554432) throw new IllegalArgumentException("Invalid dimensions "+w+"x"+h);
        o.inJustDecodeBounds=false;
        Bitmap bmp=BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        if(bmp==null)throw new IllegalArgumentException("Invalid artwork");
        try{
            if(bmp.getConfig()!=Bitmap.Config.ARGB_8888 || bmp.getRowBytes()!=w*4)throw new IllegalArgumentException("Unexpected bitmap layout");
            int size=w*h*4;
            // Environment loads and builder callbacks run synchronously on the renderer.
            if(staging==null || staging.capacity()<size)staging=ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
            staging.clear();bmp.copyPixelsToBuffer(staging);staging.flip();
            b.data(staging,w,h);
        }finally{bmp.recycle();}
    }
    public static Texture png(String name, ByteBuffer src){
        return Texture.create(name,b->pixels(b,src));
    }
    // Pack variants may ship the same art at 720p/1080p/4K. Validate the
    // aspect ratio the scene expects instead of exact pixels.
    public static boolean sameAspect(int gotW,int gotH,int wantW,int wantH){
        if(gotW<1||gotH<1)return false;
        return Math.abs((double)gotW/gotH-(double)wantW/wantH)<0.01;
    }
    public static final class Access {
        private final Field f;
        public Access(Class<?> c,String n,Class<?> t)throws ReflectiveOperationException{
            f=c.getDeclaredField(n);
            if(f.getType()!=t) throw new NoSuchFieldException(n);
            f.setAccessible(true);
        }
        public Object get(Object o){try{return f.get(o);}catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
        public void set(Object o,Object v){try{f.set(o,v);}catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
    }
    public static boolean accessible(Field f){f.setAccessible(true);return true;}
}

