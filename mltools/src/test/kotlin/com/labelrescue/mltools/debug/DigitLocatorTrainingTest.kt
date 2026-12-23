package com.labelrescue.mltools.debug

import org.junit.Test

/**
 * Not a test: the name the PC runner job "photo-test DigitLocatorTrainingTest" carries (owner, Dec 23: an alias the
 * installed runner accepts). tools/pc-runner/box/run-job.sh sees the name and runs the Digit Locator training
 * (training/train_all.sh, TEACH locator) with the job's photos instead of a gradle test; `--scale 0.05` = Baby.
 * Remove together with the alias once the runner knows `train --teach locator`.
 */
class DigitLocatorTrainingTest {
    @Test fun alias() { println("Digit Locator training runs as a PC job under this name (run-job.sh); nothing to do here") }
}
