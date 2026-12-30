package io.github.mariogarcia79.oledlink.application

import io.github.mariogarcia79.oledlink.domain.imaging.ContentComposer
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.DisplayGeometry
import io.github.mariogarcia79.oledlink.domain.model.ImageOptions
import io.github.mariogarcia79.oledlink.domain.model.MediaSource
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import io.github.mariogarcia79.oledlink.domain.model.TextItems
import io.github.mariogarcia79.oledlink.domain.model.TextOptions
import io.github.mariogarcia79.oledlink.domain.port.inbound.PrepareMemeUseCase
import io.github.mariogarcia79.oledlink.domain.port.outbound.MediaDecoder
import io.github.mariogarcia79.oledlink.domain.port.outbound.TextRasterizer

class ContentPreparationService(
    private val mediaDecoder: MediaDecoder,
    private val textRasterizer: TextRasterizer,
    private val composer: ContentComposer = ContentComposer(),
) : PrepareMemeUseCase {
    override suspend fun loadMedia(source: MediaSource): SourceMedia = mediaDecoder.decode(source, WORKING_SIZE)

    override fun compose(media: SourceMedia, name: String, options: ImageOptions): DisplayContent =
        composer.composeImage(media, name, options)

    /**
     * Text for the keychain, always broken into lines at the edge of the screen: still if the lines fit, moving
     * up if they do not. [vertical] false: a keychain with protocol < 3, which only knows one moving line.
     */
    suspend fun composeText(text: String, options: TextOptions, vertical: Boolean = true): DisplayContent {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "Empty text" }
        val singleLine = clean.replace(Regex("\\s+"), " ")
        val name = TextItems.name(singleLine)
        val block = textRasterizer.renderWrapped(clean, DisplayGeometry.WIDTH, DisplayGeometry.HEIGHT, options.size.px, options.style)
        if (block.height <= DisplayGeometry.HEIGHT) return composer.composeFittedText(block, name, options.invert)
        if (vertical) return composer.composeVerticalText(block, name, options.scrollSpeed, options.invert)
        val line = textRasterizer.renderLine(
            text = singleLine,
            height = DisplayGeometry.HEIGHT,
            fontSizePx = options.size.px,
            style = options.style,
            maxWidth = composer.maxScrollWidth,
        )
        return composer.composeScrollingText(line, name, options.scrollSpeed, options.invert)
    }

    companion object {
        /** Maximum working size before going down to 128x64 (leaves room for cropping). */
        const val WORKING_SIZE = 384
    }
}
