package com.sasakiy84.beryfreader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import org.json.JSONArray;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

/** NDLOCR-Lite inference adapted from 方解抄 for complete PDF pages. */
final class OcrEngine implements AutoCloseable {
    private final Context context;
    private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
    private final Map<String, OrtSession> sessions = new HashMap<>();
    private final String[] charset;
    private static final String DETECTOR = "deim-s-1024x1024-261124.onnx";
    private static final String SHORT = "parseq-ndl-24x256-30-tiny-499epoch-261124.onnx";
    private static final String MEDIUM = "parseq-ndl-24x384-50-tiny-278epoch-261124.onnx";
    private static final String LONG = "parseq-ndl-24x768-100-tiny-153epoch-261124.onnx";

    OcrEngine(Context context) throws Exception {
        this.context = context.getApplicationContext();
        try (InputStream input = context.getAssets().open("charset.json")) {
            JSONArray characters = new JSONArray(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            charset = new String[characters.length()];
            for (int i = 0; i < charset.length; i++) charset[i] = characters.getString(i);
        }
    }

    private OrtSession session(String name) throws IOException, OrtException {
        OrtSession cached = sessions.get(name);
        if (cached != null) return cached;
        OrtSession loaded;
        try (var asset = context.getAssets().openFd("models/" + name);
             var input = asset.createInputStream();
             var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(name.equals(DETECTOR) ? Math.min(4, Runtime.getRuntime().availableProcessors()) : 2);
            options.setInterOpNumThreads(1);
            // The model is stored uncompressed inside the APK. Map just its byte range.
            var model = input.getChannel().map(FileChannel.MapMode.READ_ONLY, asset.getStartOffset(), asset.getLength());
            loaded = environment.createSession(model, options);
        }
        sessions.put(name, loaded);
        return loaded;
    }

    private record Detection(Rect box, float confidence, int tier, OcrLine.Kind kind) {}

    List<OcrLine> read(Bitmap page) throws Exception {
        checkCancelled();
        List<OcrLine> lines = new ArrayList<>();
        for (Detection detection : detect(page, session(DETECTOR))) {
            checkCancelled();
            Rect box = detection.box;
            if (detection.kind.isImage()) {
                lines.add(new OcrLine(box.left, box.top, box.right, box.bottom, "", detection.kind));
                continue;
            }
            Bitmap crop = Bitmap.createBitmap(page, box.left, box.top, box.width(), box.height());
            try {
                String text = recognize(crop, detection);
                if (!text.isBlank() || detection.kind == OcrLine.Kind.CAPTION) {
                    lines.add(new OcrLine(box.left, box.top, box.right, box.bottom, text, detection.kind));
                }
            } finally {
                if (crop != page) crop.recycle();
            }
        }
        return ReadingOrder.sort(lines);
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private List<Detection> detect(Bitmap image, OrtSession detector) throws Exception {
        int side = Math.max(image.getWidth(), image.getHeight());
        List<String> inputNames = new ArrayList<>(detector.getInputNames());
        long[] inputShape = ((TensorInfo) detector.getInputInfo().get(inputNames.get(0)).getInfo()).getShape();
        int inputHeight = (int) inputShape[2], inputWidth = (int) inputShape[3];
        Bitmap resized = Bitmap.createBitmap(inputWidth, inputHeight, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(resized);
        canvas.drawColor(Color.BLACK);
        float ratio = inputWidth / (float) side;
        canvas.drawBitmap(image, null, new RectF(0, 0, image.getWidth() * ratio, image.getHeight() * ratio),
                new Paint(Paint.FILTER_BITMAP_FLAG));
        float[] pixels = channels(resized, true);
        resized.recycle();
        List<Detection> candidates = new ArrayList<>();
        List<Rect> excluded = new ArrayList<>();
        List<Rect> imageRegions = new ArrayList<>();
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(pixels), new long[]{1, 3, inputHeight, inputWidth});
             OnnxTensor dimensions = OnnxTensor.createTensor(environment, new long[][]{{inputHeight, inputWidth}});
             OrtSession.Result result = detector.run(Map.of(inputNames.get(0), tensor, inputNames.get(1), dimensions))) {
            long[] labels = longValues(result.get(0));
            FloatBuffer boxes = ((OnnxTensor) result.get(1)).getFloatBuffer();
            FloatBuffer scores = ((OnnxTensor) result.get(2)).getFloatBuffer();
            long[] counts = result.size() > 3 ? longValues(result.get(3)) : null;
            for (int i = 0; i < labels.length; i++) {
                int label = (int) labels[i];
                float confidence = scores.get(i);
                // NDLOCR exports the IDs from src/config/ndl.yaml with a one-based offset.
                if (confidence <= 0.2f || label < 2 || label > 17 || label == 14 || label == 15) continue;
                float scale = side / (float) inputWidth;
                Rect box = new Rect(
                        Math.max(0, (int) (boxes.get(i * 4) * scale)),
                        Math.max(0, (int) (boxes.get(i * 4 + 1) * scale)),
                        Math.min(image.getWidth(), (int) (boxes.get(i * 4 + 2) * scale)),
                        Math.min(image.getHeight(), (int) (boxes.get(i * 4 + 3) * scale)));
                if (box.width() < 2 || box.height() < 2) continue;
                OcrLine.Kind kind = switch (label) {
                    case 2, 5, 6 -> OcrLine.Kind.TEXT;
                    case 3 -> OcrLine.Kind.CAPTION;
                    case 7, 12, 13 -> OcrLine.Kind.FIGURE;
                    case 16 -> OcrLine.Kind.TABLE_IMAGE;
                    case 17 -> OcrLine.Kind.HEADING;
                    default -> null;
                };
                if (kind == null) {
                    excluded.add(box);
                    continue;
                }
                if (kind.isImage()) imageRegions.add(box);
                candidates.add(new Detection(box, confidence, counts == null ? 1 : (int) counts[i], kind));
            }
        }
        candidates.removeIf(line -> !line.kind.isImage() && (mostlyCovered(line.box, excluded)
                || (line.kind != OcrLine.Kind.CAPTION && mostlyCovered(line.box, imageRegions))));
        candidates.sort(Comparator.comparingDouble(Detection::confidence).reversed());
        List<Detection> kept = new ArrayList<>();
        for (Detection candidate : candidates) {
            boolean duplicate = false;
            for (Detection other : kept) {
                if (candidate.kind != other.kind && !(candidate.kind.isImage() && other.kind.isImage())) continue;
                float area = overlapArea(candidate.box, other.box);
                float union = candidate.box.width() * (float) candidate.box.height()
                        + other.box.width() * (float) other.box.height() - area;
                if (area / union > 0.65f) { duplicate = true; break; }
            }
            if (!duplicate) kept.add(candidate);
        }
        return kept;
    }

    private static float overlapArea(Rect first, Rect second) {
        return Math.max(0, Math.min(first.right, second.right) - Math.max(first.left, second.left))
                * (float) Math.max(0, Math.min(first.bottom, second.bottom) - Math.max(first.top, second.top));
    }

    private static boolean mostlyCovered(Rect box, List<Rect> regions) {
        float limit = box.width() * (float) box.height() * 0.65f;
        return regions.stream().anyMatch(region -> overlapArea(box, region) >= limit);
    }

    private static long[] longValues(OnnxValue value) {
        OnnxTensor tensor = (OnnxTensor) value;
        long[] values = new long[(int) tensor.getInfo().getNumElements()];
        java.nio.LongBuffer buffer = tensor.getLongBuffer();
        buffer.get(values);
        return values;
    }

    private String recognize(Bitmap image, Detection detection) throws Exception {
        // A tight crop can make a short, horizontal folio nearly square.
        boolean horizontalFolio = detection.kind == OcrLine.Kind.PAGE_NUMBER
                && image.getHeight() <= image.getWidth() * 1.2f;
        boolean rotate = !horizontalFolio && image.getHeight() > image.getWidth() * 0.8f;
        int tier = horizontalFolio ? 3 : detection.tier;
        if (tier == 3) {
            String text = recognize(image, SHORT, 256, rotate);
            if (text.codePointCount(0, text.length()) < 25) return text;
            checkCancelled();
            tier = 2;
        }
        if (tier == 2) {
            String text = recognize(image, MEDIUM, 384, rotate);
            if (text.codePointCount(0, text.length()) < 45) return text;
            checkCancelled();
        }
        return recognize(image, LONG, 768, rotate);
    }

    private String recognize(Bitmap image, String model, int width, boolean rotate) throws Exception {
        Bitmap horizontal = image;
        if (rotate) {
            Matrix rotation = new Matrix();
            rotation.postRotate(-90);
            horizontal = Bitmap.createBitmap(image, 0, 0, image.getWidth(), image.getHeight(), rotation, true);
        }
        Bitmap resized = Bitmap.createScaledBitmap(horizontal, width, 24, true);
        float[] pixels = channels(resized, false);
        if (resized != image && resized != horizontal) resized.recycle();
        if (horizontal != image) horizontal.recycle();
        OrtSession recognizer = session(model);
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(pixels), new long[]{1, 3, 24, width});
             OrtSession.Result result = recognizer.run(Map.of(recognizer.getInputNames().iterator().next(), tensor))) {
            OnnxTensor output = (OnnxTensor) result.get(0);
            long[] shape = output.getInfo().getShape();
            FloatBuffer logits = output.getFloatBuffer();
            return decode(logits, (int) shape[1], (int) shape[2], charset);
        }
    }

    static String decode(FloatBuffer logits, int steps, int classes, String[] characters) {
        StringBuilder text = new StringBuilder();
        for (int step = 0; step < steps; step++) {
            int best = 0;
            for (int index = 1; index < classes; index++) {
                if (logits.get(step * classes + index) > logits.get(step * classes + best)) best = index;
            }
            if (best == 0) break;
            if (best > characters.length) break;
            text.append(characters[best - 1]);
        }
        return text.toString().replace(" 、", "、").replace("、 ", "、")
                .replace(" 。", "。").replace("。 ", "。");
    }

    private static float[] channels(Bitmap bitmap, boolean detector) {
        int size = bitmap.getWidth() * bitmap.getHeight();
        int[] colors = new int[size];
        bitmap.getPixels(colors, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
        float[] output = new float[size * 3];
        float[] mean = {0.485f, 0.456f, 0.406f};
        float[] std = {0.229f, 0.224f, 0.225f};
        for (int channel = 0; channel < 3; channel++) {
            int shift = detector ? 16 - channel * 8 : channel * 8;
            for (int i = 0; i < size; i++) {
                int value = (colors[i] >> shift) & 255;
                output[channel * size + i] = detector ? (value / 255f - mean[channel]) / std[channel] : value / 127.5f - 1f;
            }
        }
        return output;
    }

    @Override public void close() throws OrtException {
        for (OrtSession session : sessions.values()) session.close();
        sessions.clear();
    }
}
