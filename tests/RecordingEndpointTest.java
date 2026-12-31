package com.dingdong.wake;
public final class RecordingEndpointTest {
    private static void expect(boolean ok, String message) {if (!ok) throw new AssertionError(message);}
    public static void main(String[] args) {
        RecordingEndpoint silence=new RecordingEndpoint(5);
        for(int i=0;i<139;i++) expect(silence.accept(false)==null,"early no-speech");
        expect("no-speech".equals(silence.accept(false)),"silence never ends");
        RecordingEndpoint spike=new RecordingEndpoint(5);
        for(int i=0;i<4;i++) spike.accept(true);
        for(int i=0;i<135;i++) expect(spike.accept(false)==null,"noise became speech");
        expect("no-speech".equals(spike.accept(false)),"noise upload");
        RecordingEndpoint phrase=new RecordingEndpoint(5);
        for(int i=0;i<50;i++) expect(phrase.accept(true)==null,"cut speech");
        for(int i=0;i<44;i++) expect(phrase.accept(false)==null,"cut trailing pause");
        expect("vad-tail".equals(phrase.accept(false)),"missing endpoint");
        RecordingEndpoint continuous=new RecordingEndpoint(5);
        for(int i=0;i<599;i++) expect(continuous.accept(true)==null,"early max duration");
        expect("timeout".equals(continuous.accept(true)),"unbounded duration");
        RecordingEndpoint briefPause=new RecordingEndpoint(5);
        for(int i=0;i<20;i++) briefPause.accept(true);
        for(int i=0;i<30;i++) expect(briefPause.accept(false)==null,"natural pause cut");
        for(int i=0;i<20;i++) expect(briefPause.accept(true)==null,"second word cut");
        expect(briefPause.heardSpeech(),"speech not recorded");
        System.out.println("ENDPOINT_TESTS_OK cases=5");
    }
}
