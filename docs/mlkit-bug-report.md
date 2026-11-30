# ML Kit bug report (to file at https://github.com/googlesamples/mlkit/issues)

**Title:** Text Recognition v2 (bundled): SIGSEGV in libmlkit_google_ocr_pipeline.so when several images are processed at the same time

**Library:** com.google.mlkit:text-recognition (bundled Latin model)
**Device:** Samsung SM-S948U, Android 16 (also seen on several app builds)

**What happens**
The app crashes with a native SIGSEGV (SEGV_ACCERR) inside `libmlkit_google_ocr_pipeline.so`
when `TextRecognizer.process(InputImage)` is called from several threads at the same time.

**Steps to reproduce**
1. Create one `TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)` and keep it
   open (never closed during the test).
2. From 4 background threads, each call `process(InputImage.fromBitmap(...))` on a different
   large image (about 3000×4000 camera frames and crops), and wait on the Task.
3. Repeat for a few dozen images. Within about a minute the process dies.

**Expected:** concurrent calls either work or are queued internally. The docs don't say that
calls must be serialized.
**Actual:** native crash (SIGSEGV, SEGV_ACCERR, fault in libmlkit_google_ocr_pipeline.so).
It did not happen with at most 2 calls at once, and it does not happen with 1.

**Workaround:** one call at a time per process, or one recognizer per separate process.

(Attach the tombstone / crash lines from the app's "Copy bug report" here.)
