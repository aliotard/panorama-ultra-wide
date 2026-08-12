#include <jni.h>
#include <string>
#include <vector>
#include <opencv2/opencv.hpp>
#include <opencv2/stitching.hpp>
#include <android/log.h>

#define LOG_TAG "PanoramaStitcher"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_panorama_jni_StitchingEngine_stitchImages(
        JNIEnv *env,
        jobject thiz,
        jobjectArray image_paths,
        jstring output_path) {

    jsize len = env->GetArrayLength(image_paths);
    LOGD("Starting stitching of %d images", len);

    if (len < 2) {
        LOGE("Need at least 2 images to stitch!");
        return -1; // Not enough images
    }

    std::vector<cv::Mat> images;
    for (int i = 0; i < len; i++) {
        jstring j_path = (jstring) env->GetObjectArrayElement(image_paths, i);
        const char *c_path = env->GetStringUTFChars(j_path, nullptr);
        std::string path(c_path);
        
        LOGD("Loading image %d: %s", i, path.c_str());
        cv::Mat img = cv::imread(path);
        if (img.empty()) {
            LOGE("Failed to read image: %s", path.c_str());
            env->ReleaseStringUTFChars(j_path, c_path);
            return -2; // Read error
        }
        images.push_back(img);
        env->ReleaseStringUTFChars(j_path, c_path);
    }

    const char *c_out_path = env->GetStringUTFChars(output_path, nullptr);
    std::string out_path(c_out_path);
    LOGD("Output path: %s", out_path.c_str());

    // Create a Stitcher instance
    // cv::Stitcher::PANORAMA represents a standard panorama stitching pipeline
    cv::Ptr<cv::Stitcher> stitcher = cv::Stitcher::create(cv::Stitcher::PANORAMA);
    
    cv::Mat result;
    LOGD("Running stitcher...");
    cv::Stitcher::Status status = stitcher->stitch(images, result);
    LOGD("Stitcher completed with status code: %d", (int)status);

    if (status == cv::Stitcher::OK) {
        LOGD("Stitching successful! Saving result...");
        std::vector<int> compression_params;
        compression_params.push_back(cv::IMWRITE_JPEG_QUALITY);
        compression_params.push_back(100); // 100% quality JPEG
        
        bool success = cv::imwrite(out_path, result, compression_params);
        if (!success) {
            LOGE("Failed to save stitched image to %s", out_path.c_str());
            status = (cv::Stitcher::Status)-3; // Save error
        }
    } else {
        LOGE("Stitching failed! Status code: %d", (int)status);
    }

    env->ReleaseStringUTFChars(output_path, c_out_path);
    return (jint) status;
}
