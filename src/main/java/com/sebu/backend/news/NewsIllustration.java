package com.sebu.backend.news;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

final class NewsIllustration {
    private static final int MAX_SHAPES = 24;
    private static final Map<String, String> COLORS = Map.of(
            "blue", "#3182f6", "sky", "#95c0ff", "ice", "#dbeafe", "ink", "#142747", "white", "#ffffff");

    private NewsIllustration() {}

    static String render(JsonNode shapes) {
        if (shapes == null || !shapes.isArray() || shapes.isEmpty() || shapes.size() > MAX_SHAPES) return null;
        var svg = new StringBuilder("""
                <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 200">
                <rect width="400" height="200" fill="#ebf3ff"/>
                """);
        for (var shape : shapes) {
            String element = renderShape(shape);
            if (element == null) return null;
            svg.append(element).append('\n');
        }
        return svg.append("</svg>\n").toString();
    }

    private static String renderShape(JsonNode shape) {
        if (!shape.isObject() || shape.size() != 6) return null;
        var color = COLORS.get(shape.path("color").asText());
        if (color == null) return null;
        int x = coordinate(shape, "x");
        int y = coordinate(shape, "y");
        int w = coordinate(shape, "w");
        int h = coordinate(shape, "h");
        if (x < 48 || x > 352 || y < 12 || y > 188 || w < 1 || h < 1 || w > 352 - x || h > 188 - y) {
            return null;
        }
        return switch (shape.path("kind").asText()) {
            case "roundRect" -> """
                    <rect x="%d" y="%d" width="%d" height="%d" rx="%d" fill="%s"/>""".formatted(
                    x, y, w, h, Math.min(12, Math.min(w, h) / 2), color);
            case "ellipse" -> """
                    <ellipse cx="%s" cy="%s" rx="%s" ry="%s" fill="%s"/>""".formatted(
                    x + w / 2.0, y + h / 2.0, w / 2.0, h / 2.0, color);
            case "arc" -> """
                    <path d="M%d %d Q%d %d %d %d" fill="none" stroke="%s" stroke-width="5" stroke-linecap="round"/>""".formatted(
                    x, y + h, x + w / 2, y, x + w, y + h, color);
            case "arcDown" -> """
                    <path d="M%d %d Q%d %d %d %d" fill="none" stroke="%s" stroke-width="5" stroke-linecap="round"/>""".formatted(
                    x, y, x + w / 2, y + h, x + w, y, color);
            case "line" -> """
                    <path d="M%d %d L%d %d" fill="none" stroke="%s" stroke-width="5" stroke-linecap="round"/>""".formatted(
                    x, y + h, x + w, y, color);
            case "lineDown" -> """
                    <path d="M%d %d L%d %d" fill="none" stroke="%s" stroke-width="5" stroke-linecap="round"/>""".formatted(
                    x, y, x + w, y + h, color);
            default -> null;
        };
    }

    private static int coordinate(JsonNode shape, String key) {
        var value = shape.path(key);
        return value.isIntegralNumber() && value.canConvertToInt() ? value.intValue() : -1;
    }
}
