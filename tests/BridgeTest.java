import cn.tingxu.lab.Native;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
public class BridgeTest {
    public static void main(String[] a) throws Exception {
        int[] progress = {0};
        Native api = new Native((i,label) -> {
            if (i < progress[0] || i > 100 || label.isEmpty()) throw new AssertionError("progress");
            progress[0] = i; return true;
        });
        api.convert(a[0],a[1],48000,1);
        if(Math.abs(Files.size(Path.of(a[1]))*3-Files.size(Path.of(a[0])))>8)throw new AssertionError("length");
        byte[] data = api.analyze("models",a[1],1,1,0);
        String raw = new String(data,StandardCharsets.UTF_8);
        if(!raw.contains("时间早上九点") || progress[0]!=100)throw new AssertionError("JNI transcription");
        try{
            new Native((i,label)->false).analyze("models",a[1],1,1,0);
            throw new AssertionError("cancel not handled");
        }catch(Exception expected){if(!expected.getMessage().contains("停止"))throw expected;}
        System.out.println("Kotlin + JNI: 48 to 16 kHz, ASR, progress, cancellation OK");
    }
}
