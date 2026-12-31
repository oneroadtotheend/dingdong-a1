package com.dingdong.wake;

/** Endpoint timing follows captured PCM time, independently of decoder scheduling. */
final class RecordingEndpoint {
    private final int speechFramesRequired;
    private int elapsedMs, consecutiveSpeech, lastSpeechMs;
    private boolean heardSpeech;
    RecordingEndpoint(int speechFramesRequired) {
        if (speechFramesRequired<1) throw new IllegalArgumentException("speech frames");
        this.speechFramesRequired=speechFramesRequired;
    }
    String accept(boolean speech) {
        elapsedMs+=20;
        consecutiveSpeech=speech ? consecutiveSpeech+1 : 0;
        if (consecutiveSpeech>=speechFramesRequired) {
            heardSpeech=true;
            lastSpeechMs=elapsedMs;
        }
        if (elapsedMs>=12000) return "timeout";
        if (!heardSpeech && elapsedMs>=2800) return "no-speech";
        if (heardSpeech && elapsedMs>=700 && elapsedMs-lastSpeechMs>=900) return "vad-tail";
        return null;
    }
    boolean heardSpeech() {return heardSpeech;}
}
