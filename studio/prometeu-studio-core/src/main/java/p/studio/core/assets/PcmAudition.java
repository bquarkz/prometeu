package p.studio.core.assets;

import javax.sound.sampled.*;
import p.studio.api.assets.WavLibrary;

/** Keeps decoded PCM for scrubbing. The output line's rendered frame count drives the playhead. */
final class PcmAudition implements WavLibrary.Audition {
    private final SourceDataLine output;
    private final byte[] pcm, loopPcm;
    private final int frameSize, frames;
    private int startFrame, nextFrame;
    private long renderedAtStart;
    private boolean playing, repeat, closed;
    private RuntimeException failure;

    PcmAudition(AudioFormat format, byte[] pcm) throws LineUnavailableException {
        this.pcm = pcm;
        frameSize = format.getFrameSize();
        frames = pcm.length / frameSize;
        output = AudioSystem.getSourceDataLine(format);
        try {
            output.open(format, Math.max(256, (int) format.getFrameRate() / 20) * frameSize);
            // Batch very short effects when looping, including a one-frame WAV.
            int copies = Math.max(1, output.getBufferSize() / pcm.length);
            loopPcm = copies == 1 ? pcm : new byte[copies * pcm.length];
            if (copies > 1) {
                for (int i = 0; i < copies; i++)
                    System.arraycopy(pcm, 0, loopPcm, i * pcm.length, pcm.length);
            }
            Thread.ofPlatform().daemon().name("studio-wav-output").start(this::pump);
        } catch (LineUnavailableException | RuntimeException error) {
            output.close();
            throw error;
        }
    }

    @Override
    public synchronized void play(int frame, boolean repeat) {
        if (closed) throw new IllegalStateException("Audio output closed");
        output.stop();
        output.flush();
        this.repeat = repeat;
        startFrame = nextFrame = Math.clamp(frame, 0, frames);
        renderedAtStart = output.getLongFramePosition();
        playing = startFrame < frames;
        if (playing) output.start();
        notifyAll();
    }

    @Override
    public synchronized void pause() {
        if (!playing) return;
        output.stop();
        startFrame = frame();
        playing = false;
        output.flush();
    }

    @Override
    public synchronized int frame() {
        if (failure != null) throw failure;
        if (!playing) return startFrame;
        long pos = startFrame + Math.max(0, output.getLongFramePosition() - renderedAtStart);
        return (int) (repeat ? pos % frames : Math.min(frames, pos));
    }

    @Override
    public synchronized boolean running() {
        return playing;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        playing = false;
        output.stop();
        output.flush();
        output.close();
        notifyAll();
    }

    private synchronized void pump() {
        try {
            while (!closed) {
                if (!playing) {
                    wait();
                    continue;
                }
                // Only write bytes that fit, so transport commands never wait on a full output
                // buffer.
                byte[] source = repeat ? loopPcm : pcm;
                int end = source.length / frameSize;
                int count = Math.min(output.available() / frameSize, end - nextFrame);
                if (count > 0) {
                    int written = output.write(source, nextFrame * frameSize, count * frameSize);
                    if (written == 0) wait(5);
                    nextFrame += written / frameSize;
                    if (repeat && nextFrame == end) nextFrame = 0;
                    continue;
                }
                if (!repeat
                        && nextFrame == frames
                        && (frame() == frames || output.available() >= output.getBufferSize())) {
                    output.stop();
                    startFrame = frames;
                    playing = false;
                } else wait(5);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
        } catch (RuntimeException error) {
            failure = error;
            close();
        }
    }
}
