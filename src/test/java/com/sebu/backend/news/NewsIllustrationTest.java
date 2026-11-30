package com.sebu.backend.news;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NewsIllustrationTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void drawsDescendingLinesAndLowerContoursWithinTheirBounds() throws Exception {
        var shapes = json.readTree("""
                [{"kind":"arcDown","color":"ink","x":100,"y":50,"w":80,"h":40},
                 {"kind":"lineDown","color":"blue","x":100,"y":50,"w":80,"h":40}]
                """);
        assertThat(NewsIllustration.render(shapes)).contains("M100 50 Q140 90 180 50", "M100 50 L180 90");
    }

    @Test
    void requiresTheVisualSubjectToBeAnArticleKeyword() throws Exception {
        var drawing = json.readTree("""
                {"visualKeyword":"망막 스캔","illustration":[
                  {"kind":"ellipse","color":"blue","x":100,"y":50,"w":180,"h":60}]}
                """);
        assertThat(ClaudeNewsClient.renderKeywordIllustration(drawing, List.of("망막 스캔", "딥러닝")))
                .contains("<ellipse");
        assertThatThrownBy(() -> ClaudeNewsClient.renderKeywordIllustration(drawing, List.of("군집위성")))
                .isInstanceOf(NewsFailure.class);
    }

    @Test
    void rendersOnlyApprovedShapesAndColorsOnTheCardCanvas() throws Exception {
        var shapes = json.readTree("""
                [{"kind":"roundRect","color":"blue","x":140,"y":72,"w":120,"h":60},
                 {"kind":"ellipse","color":"ink","x":155,"y":124,"w":24,"h":24},
                 {"kind":"arc","color":"sky","x":178,"y":32,"w":44,"h":20}]
                """);
        assertThat(NewsIllustration.render(shapes)).contains("viewBox=\"0 0 400 200\"", "fill=\"#3182f6\"",
                "<ellipse", "<path");
    }

    @Test
    void rejectsInvalidCoordinatesAndMarkupWithoutCreatingAnImage() throws Exception {
        var malicious = json.readTree("""
                [{"kind":"script","color":"blue","x":140,"y":72,"w":120,"h":60}]
                """);
        var outside = json.readTree("""
                [{"kind":"roundRect","color":"blue","x":350,"y":72,"w":120,"h":60}]
                """);
        var externalColor = json.readTree("""
                [{"kind":"ellipse","color":"url(https://example.com/image.svg)","x":140,"y":72,"w":60,"h":60}]
                """);
        assertThat(NewsIllustration.render(malicious)).isNull();
        assertThat(NewsIllustration.render(outside)).isNull();
        assertThat(NewsIllustration.render(externalColor)).isNull();
        assertThat(NewsIllustration.render(null)).isNull();
    }
}
