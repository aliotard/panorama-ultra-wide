package com.example.panorama.jni

import android.util.Log

object StitchingEngine {
    private const val TAG = "StitchingEngine"

    init {
        try {
            System.loadLibrary("panorama-native")
            Log.d(TAG, "Native libraries loaded successfully!")
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Failed to load native libraries!", e)
        }
    }

    /**
     * Stitches multiple images into a single panorama.
     * @param imagePaths Array of absolute paths to the input images.
     * @param outputPath Absolute path where the stitched image should be saved.
     * @return 0 if successful, otherwise OpenCV Stitcher error status code.
     */
    external fun stitchImages(imagePaths: Array<String>, outputPath: String): Int
}
