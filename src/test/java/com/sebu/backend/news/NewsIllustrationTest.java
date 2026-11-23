package com.sebu.backend.news;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NewsIllustrationTest {
    private final ObjectMapper json = new ObjectMapper();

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
