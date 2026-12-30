@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import space.opensensor.imports.ImportSource
import space.opensensor.storage.copyBytesInto
import kotlin.js.Promise

/** One file the person chose or dropped. The browser reads it in slices, so a large zip is never in memory as a whole. */
internal class BrowserFile(private val file: JsAny) : ImportSource {
    override val name: String = nameOf(file)
    override val size: Long = sizeOf(file).toLong()

    override suspend fun read(offset: Long, length: Int): ByteArray {
        val view = try {
            slice(file, offset.toDouble(), (offset + length).toDouble()).await<JsAny>()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // A browser's own error is no Exception in Kotlin, and its words can hold the name of the file.
            throw IllegalStateException("the browser cannot read this file")
        }
        val read = lengthOf(view)
        return ByteArray(read).also { view.copyBytesInto(it, 0, read) }
    }
}

/** Opens the file dialog of the browser. Call it from a tap. [onChosen] is not called when the person closes the dialog. */
internal fun chooseFiles(onChosen: (List<ImportSource>) -> Unit) = openDialog { files -> onChosen(sources(files)) }

/** Takes files dropped anywhere on the page until [close] is called. Without it the browser would open a dropped file instead of the app. */
internal class DropArea(onOver: (Boolean) -> Unit, onDropped: (List<ImportSource>) -> Unit) {
    private val listeners = listenToDrops({ over -> onOver(over.toBoolean()) }, { files -> onDropped(sources(files)) })

    fun close() = stopDrops(listeners)
}

private fun sources(files: JsArray<JsAny>): List<ImportSource> = (0 until files.length).mapNotNull { files[it]?.let(::BrowserFile) }

private fun nameOf(file: JsAny): String = js("file.webkitRelativePath || file.name")

private fun sizeOf(file: JsAny): Double = js("file.size")

private fun slice(file: JsAny, from: Double, to: Double): Promise<JsAny> = js("file.slice(from, to).arrayBuffer().then((buffer) => new Uint8Array(buffer))")

private fun lengthOf(view: JsAny): Int = js("view.length")

/** It names no file types, since a phone may grey out a `.parquet` file it does not know. The input lies in the page, or Safari can drop it before the answer. */
private fun openDialog(onChosen: (JsArray<JsAny>) -> Unit): Unit = js(
    """{
    document.getElementById('opensensor-files')?.remove();
    const input = document.createElement('input');
    input.id = 'opensensor-files';
    input.type = 'file';
    input.multiple = true;
    input.style.display = 'none';
    input.onchange = () => { const files = Array.from(input.files); input.remove(); if (files.length) onChosen(files); };
    input.oncancel = () => input.remove();
    document.body.appendChild(input);
    input.click();
    }""",
)

private fun listenToDrops(onOver: (JsBoolean) -> Unit, onDropped: (JsArray<JsAny>) -> Unit): JsAny = js(
    """{
    const hasFiles = (event) => event.dataTransfer && Array.from(event.dataTransfer.types).includes('Files');
    const over = (event) => { if (hasFiles(event)) { event.preventDefault(); onOver(true); } };
    const leave = (event) => { if (!event.relatedTarget) onOver(false); };
    const drop = (event) => {
        if (!hasFiles(event)) return;
        event.preventDefault();
        onOver(false);
        const files = Array.from(event.dataTransfer.files);
        if (files.length) onDropped(files);
    };
    addEventListener('dragover', over);
    addEventListener('dragleave', leave);
    addEventListener('drop', drop);
    return { over, leave, drop };
    }""",
)

private fun stopDrops(listeners: JsAny): Unit = js(
    """{
    removeEventListener('dragover', listeners.over);
    removeEventListener('dragleave', listeners.leave);
    removeEventListener('drop', listeners.drop);
    }""",
)
