package io.github.sauvio.ocr.tasker

/*
 * Copyright 2020 Google LLC. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import android.graphics.Canvas


/**
 * Graphic instance for rendering recognised text within an associated graphic overlay view.
 *
 * The boxes it outlines are the regions a caller gets in %coordinates, so the preview and the Tasker
 * variable show the same granularity instead of the picture highlighting a whole row for a date that
 * is reported on its own.
 */
class TextGraphic
constructor(
    overlay: GraphicOverlay,
    private val text: OcrText,
    private val shouldGroupTextInBlocks: Boolean,
    showLanguageTag: Boolean,
    showConfidence: Boolean
) : GraphicOverlay.Graphic(overlay) {

    private val painter = AnnotationPainter(showLanguageTag, showConfidence)

    init {
        // Redraw the overlay, as this graphic has been added.
        postInvalidate()
    }

    /** Draws the recognised boxes and their labels on the supplied canvas. */
    override fun draw(canvas: Canvas) {
        painter.draw(
            canvas,
            OcrAnnotations.of(text, shouldGroupTextInBlocks),
            ::translateX,
            ::translateY,
            isImageFlipped()
        )
    }
}
