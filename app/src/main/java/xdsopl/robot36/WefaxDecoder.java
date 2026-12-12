/*
 * WEFAX decoder for the OpenWebRX+-compatible mono FM-FAX waveform.
 *
 * The existing SSTV FM discriminator is reused, but WEFAX detection and
 * raster timing are handled independently because WEFAX has no VIS header.
 */
package xdsopl.robot36;

import java.util.Arrays;

final class WefaxDecoder {
    private static final int PHASING_LINES = 40;
    private static final int APT_DURATION_SECONDS = 5;
    private static final int APT_WINDOW_MILLIS = 400;
    private static final int APT_CHECK_HZ = 50;
    private static final int ALIGNMENT_MARGIN_MILLIS = 250;

    private enum State {
        SEARCH_APT,
        WAIT_FOR_PHASING,
        DECODE_IMAGE
    }

    private final PixelBuffer scopeBuffer;
    private final PixelBuffer imageBuffer;
    private final int sampleRate;
    private final int ioc;
    private final int lpm;
    private final int width;
    private final int height;
    private int lineSamples;
    private final int nominalLineSamples;
    private double adaptiveLineSamples;
    private long lastFaxSyncSample = -1;
    private final int aptFrequency;
    private final Demodulator demodulator;

    private final float[] aptWindow;
    private int aptWrite;
    private int aptFilled;
    private int aptCheckCounter;
    private final int aptCheckStep;

    private State state = State.SEARCH_APT;
    private long sampleCounter;
    private long phasingCaptureStart;
    private float[] phasingSamples;
    private int phasingWritten;
    private int phasingMargin;
    private float[] lineBuffer;
    private int lineFilled;
    private int imageLine;
    private int previewHeight;
    private int previewRowsWritten;
    private double whiteLevel = 1.0;
    private double blackLevel = -1.0;
    private String status;

    WefaxDecoder(PixelBuffer scopeBuffer, PixelBuffer imageBuffer, int sampleRate, int ioc, int lpm) {
        if (scopeBuffer == null) throw new IllegalArgumentException("Scope buffer is required.");
        if (imageBuffer == null) throw new IllegalArgumentException("Image buffer is required.");
        if (sampleRate < 8000) throw new IllegalArgumentException("WEFAX sample rate must be at least 8 kHz.");
        if (ioc != 576 && ioc != 288) throw new IllegalArgumentException("IOC must be 576 or 288.");
        if (lpm != 60 && lpm != 120) throw new IllegalArgumentException("Line rate must be 60 or 120 LPM.");

        this.scopeBuffer = scopeBuffer;
        this.imageBuffer = imageBuffer;
        this.sampleRate = sampleRate;
        this.ioc = ioc;
        this.lpm = lpm;
        this.width = ioc == 576 ? 1812 : 908;
        this.height = ioc == 576 ? 1400 : 700;
        this.lineSamples = Math.max(1, (int) Math.round(sampleRate * 60.0 / lpm));
        this.nominalLineSamples = this.lineSamples;
        this.adaptiveLineSamples = this.lineSamples;
        this.aptFrequency = ioc == 576 ? 300 : 675;
        this.demodulator = new Demodulator(sampleRate);
        this.aptWindow = new float[Math.max(128, sampleRate * APT_WINDOW_MILLIS / 1000)];
        this.aptCheckStep = Math.max(1, sampleRate / APT_CHECK_HZ);
        this.lineBuffer = new float[lineSamples];
        this.status = waitingStatus();
    }

    boolean matches(int rate, int expectedIoc, int expectedLpm) {
        return sampleRate == rate && ioc == expectedIoc && lpm == expectedLpm;
    }

    String getStatus() {
        return status;
    }

    private String modeName() {
        return "WEFAX IOC " + ioc + " / " + lpm + " LPM";
    }

    private String waitingStatus() {
        return modeName() + " - waiting for " + aptFrequency + " Hz APT start tone";
    }

    /*
     * Demodulator.process() replaces the first channel of the supplied buffer
     * with normalized instantaneous frequency: -1 = 1500 Hz, +1 = 2300 Hz.
     */
    boolean process(float[] audio, int channelSelect) {
        if (audio == null || audio.length == 0) return false;

        long blockStartSample = sampleCounter;
        boolean syncDetected = demodulator.process(audio, channelSelect);
        if (state == State.DECODE_IMAGE && syncDetected &&
                demodulator.syncPulseWidth == Demodulator.SyncPulseWidth.FiveMilliSeconds) {
            long syncSample = blockStartSample + demodulator.syncPulseOffset;
            if (lastFaxSyncSample >= 0) {
                long interval = syncSample - lastFaxSyncSample;
                if (interval >= nominalLineSamples * 0.90 && interval <= nominalLineSamples * 1.10)
                    adaptiveLineSamples = adaptiveLineSamples * 0.80 + interval * 0.20;
            }
            lastFaxSyncSample = syncSample;
        }
        int channels = channelSelect > 0 ? 2 : 1;
        int frames = audio.length / channels;
        boolean changed = false;

        for (int i = 0; i < frames; ++i) {
            float value = audio[i];
            long currentIndex = sampleCounter++;

            if (state == State.SEARCH_APT) {
                appendAptSample(value);
                if (aptFilled == aptWindow.length && ++aptCheckCounter >= aptCheckStep) {
                    aptCheckCounter = 0;
                    if (detectApt()) {
                        long detectedAptStart = currentIndex + 1 - aptWindow.length;
                        long estimatedFaxStart = detectedAptStart + (long) APT_DURATION_SECONDS * sampleRate;
                        phasingMargin = Math.max(1, sampleRate * ALIGNMENT_MARGIN_MILLIS / 1000);
                        phasingCaptureStart = estimatedFaxStart - phasingMargin;
                        long required = 2L * phasingMargin + (long) PHASING_LINES * lineSamples;
                        if (required > Integer.MAX_VALUE) {
                            status = "WEFAX phasing buffer is too large for this sample rate.";
                            resetSearch();
                        } else {
                            phasingSamples = new float[(int) required];
                            phasingWritten = 0;
                            state = State.WAIT_FOR_PHASING;
                            status = modeName() + " - APT detected; collecting 40 phasing lines";
                            changed = true;
                        }
                    }
                }
            } else if (state == State.WAIT_FOR_PHASING) {
                if (currentIndex >= phasingCaptureStart && phasingWritten < phasingSamples.length) {
                    phasingSamples[phasingWritten++] = value;
                    if (phasingWritten == phasingSamples.length)
                        changed |= finishPhasing();
                }
            } else if (state == State.DECODE_IMAGE) {
                lineBuffer[lineFilled++] = value;
                if (lineFilled == lineSamples) {
                    decodeRasterLine();
                    changed = true;
                }
            }
        }
        return changed;
    }

    private void appendAptSample(float value) {
        aptWindow[aptWrite] = value;
        aptWrite = (aptWrite + 1) % aptWindow.length;
        if (aptFilled < aptWindow.length) aptFilled++;
    }

    private double toneAmplitude(int frequency, double[] rmsOut) {
        double omega = 2.0 * Math.PI * frequency / sampleRate;
        double coefficient = 2.0 * Math.cos(omega);
        double previous = 0;
        double previous2 = 0;
        double sumSquares = 0;

        for (int i = 0; i < aptWindow.length; ++i) {
            float sample = aptWindow[(aptWrite + i) % aptWindow.length];
            sumSquares += sample * sample;
            double current = sample + coefficient * previous - previous2;
            previous2 = previous;
            previous = current;
        }

        double power = previous * previous + previous2 * previous2 -
                coefficient * previous * previous2;
        double amplitude = 2.0 * Math.sqrt(Math.max(0.0, power)) / aptWindow.length;
        rmsOut[0] = Math.sqrt(sumSquares / aptWindow.length);
        return amplitude;
    }

    private boolean detectApt() {
        double[] rms = new double[1];
        double amplitude = toneAmplitude(aptFrequency, rms);
        return amplitude > 0.22 && amplitude > rms[0] * 0.50;
    }

    private double meanAt(int candidateOffset, int line, double from, double to) {
        double sum = 0;
        final int points = 8;
        for (int i = 0; i < points; ++i) {
            double fraction = from + (to - from) * (i + 0.5) / points;
            int offset = candidateOffset + (int) Math.round(line * lineSamples + fraction * lineSamples);
            sum += phasingSamples[offset];
        }
        return sum / points;
    }

    private boolean finishPhasing() {
        double bestScore = 0;
        int bestOffset = -1;
        int searchEnd = 2 * phasingMargin;
        int step = Math.max(1, sampleRate / 2000);

        for (int offset = 0; offset <= searchEnd; offset += step) {
            double score = 0;
            for (int line = 0; line < PHASING_LINES; ++line) {
                double white = meanAt(offset, line, 0.005, 0.045);
                double black = meanAt(offset, line, 0.080, 0.130);
                score += white - black;
            }
            score /= PHASING_LINES;
            if (Math.abs(score) > Math.abs(bestScore)) {
                bestScore = score;
                bestOffset = offset;
            }
        }

        if (bestOffset < 0 || Math.abs(bestScore) < 0.30) {
            status = modeName() + " - phasing pattern not found; waiting for another APT tone";
            resetSearch();
            return true;
        }

        double whiteSum = 0;
        double blackSum = 0;
        for (int line = 0; line < PHASING_LINES; ++line) {
            whiteSum += meanAt(bestOffset, line, 0.005, 0.045);
            blackSum += meanAt(bestOffset, line, 0.080, 0.130);
        }
        whiteLevel = whiteSum / PHASING_LINES;
        blackLevel = blackSum / PHASING_LINES;
        if (Math.abs(whiteLevel - blackLevel) < 0.30) {
            status = modeName() + " - weak phasing contrast; waiting for another APT tone";
            resetSearch();
            return true;
        }

        imageBuffer.width = width;
        imageBuffer.height = height;
        imageBuffer.pixels = new int[width * height];
        previewHeight = Math.max(1, (int) Math.round(scopeBuffer.width * (double) height / width));
        previewRowsWritten = 0;
        Arrays.fill(scopeBuffer.pixels, 0xFF000000);
        scopeBuffer.line = 0;
        Arrays.fill(imageBuffer.pixels, 0xFF000000);
        imageBuffer.line = 0;
        imageLine = 0;
        lineFilled = 0;
        status = modeName() + " - phasing locked; decoding " + width + " x " + height;

        int imageOffset = bestOffset + PHASING_LINES * lineSamples;
        int available = phasingSamples.length - imageOffset;
        int copyCount = Math.min(lineSamples, Math.max(0, available));
        if (copyCount > 0) {
            System.arraycopy(phasingSamples, imageOffset, lineBuffer, 0, copyCount);
            lineFilled = copyCount;
        }
        phasingSamples = null;
        state = State.DECODE_IMAGE;

        if (lineFilled == lineSamples)
            decodeRasterLine();
        return true;
    }

    private void decodeRasterLine() {
        int rowOffset = imageLine * width;
        double range = whiteLevel - blackLevel;
        if (Math.abs(range) < 1.0e-6) range = 1.0;

        for (int x = 0; x < width; ++x) {
            int start = (int) ((long) x * lineSamples / width);
            int end = (int) ((long) (x + 1) * lineSamples / width);
            if (end <= start) end = Math.min(lineSamples, start + 1);

            double sum = 0;
            for (int sample = start; sample < end; ++sample)
                sum += lineBuffer[sample];

            double value = sum / Math.max(1, end - start);
            int gray = (int) Math.round((value - blackLevel) * 255.0 / range);
            gray = Math.max(0, Math.min(255, gray));
            int color = 0xFF000000 | (gray << 16) | (gray << 8) | gray;
            imageBuffer.pixels[rowOffset + x] = color;
        }

        imageLine++;
        imageBuffer.line = imageLine;

        int targetPreviewRows = (int) ((long) imageLine * previewHeight / height);
        while (previewRowsWritten < targetPreviewRows) {
            copyScopeLine(rowOffset);
            previewRowsWritten++;
        }
        lineFilled = 0;
        if (imageLine < height) {
            int adjustedLineSamples = Math.max(1, (int) Math.round(adaptiveLineSamples));
            if (adjustedLineSamples != lineSamples) {
                lineSamples = adjustedLineSamples;
                lineBuffer = new float[lineSamples];
            }
        }
        if (imageLine >= height) {
            imageBuffer.line = height;
            status = modeName() + " - image complete (" + width + " x " + height + ")";
            resetSearch();
            return;
        }
        status = modeName() + " - line " + imageLine + " / " + height;
    }

    private void copyScopeLine(int imageRowOffset) {
        int stride = scopeBuffer.width;
        int row = scopeBuffer.line;
        int offset = row * stride;
        for (int x = 0; x < stride; ++x) {
            int sourceX = (int) ((long) x * width / stride);
            sourceX = Math.min(width - 1, sourceX);
            scopeBuffer.pixels[offset + x] = imageBuffer.pixels[imageRowOffset + sourceX];
        }
        int mirror = row + scopeBuffer.height / 2;
        if (mirror < scopeBuffer.height) {
            System.arraycopy(scopeBuffer.pixels, offset, scopeBuffer.pixels, mirror * stride, stride);
        }
        scopeBuffer.line = (row + 1) % (scopeBuffer.height / 2);
    }

    private void resetSearch() {
        state = State.SEARCH_APT;
        aptWrite = 0;
        aptFilled = 0;
        aptCheckCounter = 0;
        phasingSamples = null;
        phasingWritten = 0;
        lineFilled = 0;
        lastFaxSyncSample = -1;
        adaptiveLineSamples = nominalLineSamples;
        lineSamples = nominalLineSamples;
        lineBuffer = new float[lineSamples];
    }
}
