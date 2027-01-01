package com.goreecloud.ai.preview;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One picture to be made on OpenRouter. The models are ones listed there as offered without keeping data, checked December 23, 2026. */
final class ImageRequest {
    static final java.net.URI ENDPOINT = java.net.URI.create("https://openrouter.ai/api/v1/images");
    static final int MAX_WORDS = 8_000, MAX_REFERENCES = 4, MAX_ANSWER = 28 * 1024 * 1024;

    /** The next model is tried only when one is not available, which costs nothing. */
    enum Quality {
        LOW("Low-cost", "about 2 cents", "krea/krea-2-medium-turbo", "microsoft/mai-image-2.7-flash", "google/gemini-3.1-flash-lite-image"),
        MIDDLE("Balanced", "about 4 cents", "google/gemini-nano-banana-3", "microsoft/mai-image-2.7", "google/gemini-nano-banana-2.1"),
        BEST("Best", "about 13 cents", "google/gemini-3-pro-image", "google/gemini-3.1-flash-image", "krea/krea-2-large");
        final String label, price; final List<String> models;
        Quality(String label, String price, String... models) { this.label = label; this.price = price; this.models = Collections.unmodifiableList(Arrays.asList(models)); }
    }
    enum Shape {
        SQUARE("Square", "1:1"), TALL("Tall", "3:4"), WIDE("Wide", "16:9");
        final String label, ratio;
        Shape(String label, String ratio) { this.label = label; this.ratio = ratio; }
    }
    static final class Result { final byte[] picture; final double cost; Result(byte[] picture, double cost) { this.picture = picture; this.cost = cost; } }

    final String words; final Quality quality; final Shape shape;
    private final List<byte[]> references;

    /** The provider that draws it may keep the words and pictures, or train on them. */
    final boolean mayKeep;
    ImageRequest(String words, Quality quality, Shape shape, List<byte[]> references) { this(words, quality, shape, references, false); }
    ImageRequest(String words, Quality quality, Shape shape, List<byte[]> references, boolean mayKeep) {
        this.mayKeep = mayKeep;
        this.words = WorkspaceRules.text(words, MAX_WORDS, true);
        if (references.size() > MAX_REFERENCES) throw new IllegalArgumentException("Too many pictures");
        this.quality = quality; this.shape = shape; this.references = new ArrayList<>(references);
    }

    byte[] body(String model) {
        if (!quality.models.contains(model)) throw new IllegalArgumentException("Unknown picture model");
        Map<String, Object> out = new LinkedHashMap<>(), provider = new LinkedHashMap<>();
        out.put("model", model); out.put("prompt", words); out.put("n", 1);
        // A picture that is being changed keeps its own shape.
        if (references.isEmpty()) out.put("aspect_ratio", shape.ratio);
        else {
            List<Object> all = new ArrayList<>();
            for (byte[] one : references) {
                Map<String, Object> url = new LinkedHashMap<>(), item = new LinkedHashMap<>();
                url.put("url", "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(one));
                item.put("type", "image_url"); item.put("image_url", url); all.add(item);
            }
            out.put("input_references", all);
        }
        if (!mayKeep) { provider.put("data_collection", "deny"); provider.put("zdr", true); out.put("provider", provider); }
        return Json.write(out).getBytes(StandardCharsets.UTF_8);
    }

    /** The first picture in the answer. An address instead of a picture is refused, so nothing else is ever fetched. */
    static Result read(String answer) {
        Map<String, Object> body = Json.object(answer);
        List<Object> data = Json.list(body.get("data"));
        if (data.isEmpty()) throw new Json.Bad("No picture");
        String encoded = Json.text(Json.object(data.get(0)), "b64_json");
        if (encoded == null || encoded.isEmpty()) throw new Json.Bad("No picture");
        double cost = OpenRouterRun.UNKNOWN;
        if (body.get("usage") instanceof Map && Json.object(body.get("usage")).get("cost") instanceof Json.Num) cost = Double.parseDouble(Json.object(body.get("usage")).get("cost").toString());
        return new Result(java.util.Base64.getDecoder().decode(encoded), cost);
    }

    /** Whether words typed in an ordinary message ask for a picture. Only used to offer the choice. */
    static boolean wanted(String words) {
        return words.length() < 600 && words.toLowerCase(java.util.Locale.ROOT).matches("(?s)\\s*(please |can you |could you )?(draw|paint|sketch|create|make|generate|design)( me| us)?( an?| the| some)? ([\\p{L}-]+ ){0,4}(picture|image|photo|drawing|painting|illustration|logo|poster|portrait|sketch|wallpaper)s?\\b(?! (gallery|viewer|editor|app|website|page|frame|description)).*");
    }
}
