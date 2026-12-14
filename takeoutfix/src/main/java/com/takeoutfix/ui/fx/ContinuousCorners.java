package com.takeoutfix.ui.fx;

import javafx.beans.binding.Bindings;
import javafx.scene.layout.Region;
import javafx.scene.shape.ClosePath;
import javafx.scene.shape.CubicCurveTo;
import javafx.scene.shape.HLineTo;
import javafx.scene.shape.MoveTo;
import javafx.scene.shape.Path;
import javafx.scene.shape.VLineTo;

final class ContinuousCorners {
    private ContinuousCorners() {}

    static void apply(Region surface) {
        surface.setScaleShape(false);
        surface.setCenterShape(false);
        surface.shapeProperty().bind(Bindings.createObjectBinding(() -> {
            double w = surface.getWidth();
            double h = surface.getHeight();
            double r = Math.min(24, Math.min(w, h) / 2);
            // Coincident corner controls bring curvature to zero at both straight edges.
            return new Path(new MoveTo(r, 0), new HLineTo(w - r),
                    new CubicCurveTo(w, 0, w, 0, w, r), new VLineTo(h - r),
                    new CubicCurveTo(w, h, w, h, w - r, h), new HLineTo(r),
                    new CubicCurveTo(0, h, 0, h, 0, h - r), new VLineTo(r),
                    new CubicCurveTo(0, 0, 0, 0, r, 0), new ClosePath());
        }, surface.widthProperty(), surface.heightProperty()));
    }
}
