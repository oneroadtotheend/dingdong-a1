package com.dingdong.wake;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class PcmWavTest {
    public static void main(String[] args) throws Exception {
        int passed=0;
        for (String name : new String[]{"plain", "metadata", "wrong-rate", "truncated", "odd-data"}) {
            boolean expected=name.equals("plain") || name.equals("metadata");
            try {
                short[] samples=PcmWav.decode(Files.readAllBytes(Paths.get(args[0],name+".wav")));
                if (!expected || samples.length!=3 || samples[0]!=123 || samples[1]!=-456 || samples[2]!=789) throw new AssertionError(name);
            } catch (IllegalArgumentException error) { if (expected) throw error; }
            passed++;
        }
        System.out.println("WAV parser tests passed="+passed);
    }
}
