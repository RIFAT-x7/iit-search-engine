# Phase 9C learning notes

OCR identifies characters from pixel patterns. A native PDF already contains character codes and placement information. Its searchable text can come from those codes, or the system can rasterize the page at a fixed DPI and recognize the resulting pixels. An image file needs decoding before recognition. Checking width, height and total pixels before decoding controls a different cost from bounding compressed input bytes.

Follow a scan through `DocumentStore`, `OcrService`, `OcrWorker`, `PdfOcr` and `TesseractEngine`. Explain why the app can rebuild its search index from the untouched originals, and why original downloads are separate from the text shown by the reader. On mixed PDFs, page order comes from the PDF. A gap in the positional index prevents a phrase from joining words on different OCR-containing pages.

The isolated JVM bounds Java heap, rasterization and process time. The native recognizer runs as a child with bounded pipes. Neither the Java heap limit nor a pipe size is a native RSS limit. Explain how draining both stdout and stderr prevents a producer from blocking the reader indefinitely.

Tesseract's English and Bengali models are used together. A Unicode character can have a different visual realization depending on adjacent marks, so NFC makes equivalent code-point representations comparable. CER measures edit distance between character sequences and WER between word sequences. A low error count on six printed fixtures has a narrower meaning than a broad accuracy claim. Highlighting and phrase matches use the text returned by extraction, so recognition errors can prevent an exact match.

Reopening rebuilds the index from originals. A mixed PDF admitted in Phase 9B can require OCR in Phase 9C when a separate page is detected as scanned. Failure must prevent publication, preserve the collection and release its lock. The [phase record](PHASE_9C_OFFLINE_OCR.md) distinguishes the observed disposable recovery checks from wider migration claims.
