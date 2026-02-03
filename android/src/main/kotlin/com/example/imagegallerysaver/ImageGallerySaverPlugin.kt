package com.example.imagegallerysaver

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.database.Cursor
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Environment
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.ProgressBar
import android.widget.TextView
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.MethodChannel.MethodCallHandler
import io.flutter.plugin.common.MethodChannel.Result
import io.flutter.plugin.common.PluginRegistry.Registrar
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.text.TextUtils
import android.util.Log
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream


class ImageGallerySaverPlugin : FlutterPlugin, MethodCallHandler, ActivityAware {
    private var applicationContext: Context? = null
    private var activity: Activity? = null
    private var methodChannel: MethodChannel? = null
    private var progressDialog: Dialog? = null
    private var progressBar: ProgressBar? = null
    private var progressPercentText: TextView? = null
    private val mainHandler = Handler(Looper.getMainLooper())


    companion object {
        @JvmStatic
        fun registerWith(registrar: Registrar) {
            val instance = ImageGallerySaverPlugin()
            instance.onAttachedToEngine(registrar.context(), registrar.messenger())
            instance.activity = registrar.activity()
        }
    }

    override fun onMethodCall(call: MethodCall, result: Result): Unit {
        when {
            call.method == "saveImageToGallery" -> {
                val image = call.argument<ByteArray>("imageBytes") ?: return
                val quality = call.argument<Int>("quality") ?: return
                val name = call.argument<String>("name")
                Log.d("ImageGallerySaver", "saveImageToGallery - name: $name")

                result.success(
                    saveImageToGallery(
                        BitmapFactory.decodeByteArray(
                            image,
                            0,
                            image.size
                        ), quality, name
                    )
                )
            }

            call.method == "saveFileToGallery" -> {
                val path = call.argument<String>("file") ?: return
                val name = call.argument<String>("name")
                Log.d("ImageGallerySaver", "saveFileToGallery - name: $name")
                val originalFile = File(path)

                // 检查文件是否已存在于相册中
                val existingUri = checkFileExistsInGallery(originalFile.extension, name)
                if (existingUri != null) {
                    Log.d("ImageGallerySaver", "文件已存在于相册中: $existingUri")
                    result.success(
                        SaveResultModel(
                            true,
                            existingUri.toString(),
                            "文件已保存"
                        ).toHashMap()
                    )
                    return
                }

                val fileUri = generateUri(originalFile.extension, name)

                val outputStream = applicationContext?.contentResolver?.openOutputStream(fileUri)!!
                val fileInputStream = FileInputStream(originalFile)

                GlobalScope.launch(Dispatchers.IO) {
                    // 异步执行保存逻辑
                    Log.e("导出相册", "切换到子线程")

                    val resultMap = saveFileToGallery(fileUri, outputStream, fileInputStream)

                    withContext(Dispatchers.Main) {
                        Log.e("导出相册完毕", "切换到主线程通知FLutter")
                        result.success(resultMap)
                    }
                }


            }

            else -> result.notImplemented()
        }

    }


    private fun generateUri(extension: String = "", name: String? = null): Uri {
        Log.d("ImageGallerySaver", "generateUri - name: $name, extension: $extension")
        var fileName = name ?: System.currentTimeMillis().toString()
        Log.d("ImageGallerySaver", "generateUri - fileName: $fileName")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

            val values = ContentValues()
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES)
            val mimeType = getMIMEType(extension)
            if (!TextUtils.isEmpty(mimeType)) {
                values.put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                if (mimeType!!.startsWith("video")) {
                    uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES)
                }
            }
            return applicationContext?.contentResolver?.insert(uri, values)!!
        } else {
            val storePath =
                Environment.getExternalStorageDirectory().absolutePath + File.separator + Environment.DIRECTORY_PICTURES
            val appDir = File(storePath)
            if (!appDir.exists()) {
                appDir.mkdir()
            }
            if (extension.isNotEmpty()) {
                fileName += (".$extension")
            }
            return Uri.fromFile(File(appDir, fileName))
        }
    }

    private fun getMIMEType(extension: String): String? {
        var type: String? = null;
        if (!TextUtils.isEmpty(extension)) {
            type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.toLowerCase())
        }
        return type
    }

    /**
     * 检查文件是否已存在于相册中
     */
    private fun checkFileExistsInGallery(extension: String, name: String?): Uri? {
        val context = applicationContext ?: return null

        // 生成要检查的文件名
        var fileName = name ?: System.currentTimeMillis().toString()
        if (extension.isNotEmpty() && !fileName.endsWith(".$extension", ignoreCase = true)) {
            fileName += ".$extension"
        }

        Log.d("ImageGallerySaver", "检查文件是否存在: $fileName")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+ 使用 MediaStore 查询
            var baseUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val mimeType = getMIMEType(extension)
            if (!TextUtils.isEmpty(mimeType) && mimeType!!.startsWith("video")) {
                baseUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }

            val projection =
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
            val selectionArgs = arrayOf(fileName)

            var cursor: Cursor? = null
            try {
                cursor = context.contentResolver.query(
                    baseUri,
                    projection,
                    selection,
                    selectionArgs,
                    null
                )

                if (cursor != null && cursor.moveToFirst()) {
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val id = cursor.getLong(idColumn)
                    val existingUri = Uri.withAppendedPath(baseUri, id.toString())
                    Log.d("ImageGallerySaver", "找到已存在的文件，ID: $id")
                    return existingUri
                }
            } catch (e: Exception) {
                Log.e("ImageGallerySaver", "检查文件是否存在时出错: ${e.message}")
            } finally {
                cursor?.close()
            }
        } else {
            // Android 10 以下直接检查文件系统
            val storePath = Environment.getExternalStorageDirectory().absolutePath +
                    File.separator + Environment.DIRECTORY_PICTURES
            val appDir = File(storePath)
            val targetFile = File(appDir, fileName)

            if (targetFile.exists()) {
                Log.d("ImageGallerySaver", "找到已存在的文件: ${targetFile.absolutePath}")
                return Uri.fromFile(targetFile)
            }
        }

        return null
    }

    private fun saveImageToGallery(
        bmp: Bitmap,
        quality: Int,
        name: String?
    ): HashMap<String, Any?> {
        val context = applicationContext

        // 检查文件是否已存在于相册中
        val existingUri = checkFileExistsInGallery("jpg", name)
        if (existingUri != null) {
            Log.d("ImageGallerySaver", "文件已存在于相册中: $existingUri")
            return SaveResultModel(true, existingUri.toString(), "文件已保存").toHashMap()
        }

        val fileUri = generateUri("jpg", name = name)
        return try {
            val fos = context?.contentResolver?.openOutputStream(fileUri)!!
            println("ImageGallerySaverPlugin $quality")
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos)
            fos.flush()
            fos.close()
            context!!.sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, fileUri))
            bmp.recycle()
            SaveResultModel(fileUri.toString().isNotEmpty(), fileUri.toString(), null).toHashMap()
        } catch (e: IOException) {
            SaveResultModel(false, null, e.toString()).toHashMap()
        }
    }

    private fun saveFileToGallery(
        fileUri: Uri,
        outputStream: OutputStream,
        fileInputStream: FileInputStream
    ): HashMap<String, Any?> {
        val context = applicationContext
        return try {
            // 获取文件总大小（使用 FileChannel 更准确）
            val fileChannel: FileChannel = fileInputStream.channel
            val fileSize = fileChannel.size()
            var totalBytesRead = 0L
            var lastProgress = -1

            // 在主线程显示进度条（使用 Activity Context）
            val activityContext = activity
            if (activityContext != null) {
                // 使用 CountDownLatch 等待进度条显示完成
                val latch = java.util.concurrent.CountDownLatch(1)
                mainHandler.post {
                    try {
                        // 先关闭之前的进度条（如果存在）
                        progressDialog?.dismiss()
                        progressDialog = null
                        progressBar = null
                        progressPercentText = null

                        // 创建自定义进度对话框
                        val builder = AlertDialog.Builder(activityContext)
                        builder.setTitle("保存到相册中...")
                        builder.setCancelable(false)

                        // 创建自定义布局（使用代码创建，避免依赖XML资源）
                        val customLayout = android.widget.LinearLayout(activityContext).apply {
                            orientation = android.widget.LinearLayout.VERTICAL
                            setPadding(50, 30, 50, 30)
                            setBackgroundColor(Color.parseColor("#ffffff")) // 修复：添加 # 前缀

                            // 创建水平容器用于进度条和百分比
                            val progressContainer = android.widget.LinearLayout(activityContext).apply {
                                orientation = android.widget.LinearLayout.HORIZONTAL
                            }
                            
                            // 设置 progressContainer 的布局参数
                            val containerParams = android.widget.LinearLayout.LayoutParams(
                                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                            )

                            // 创建进度条
                            progressBar = ProgressBar(
                                activityContext,
                                null,
                                android.R.attr.progressBarStyleHorizontal
                            ).apply {
                                max = 100
                                progress = 0
                                // 设置进度条为红色
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                                    progressTintList = ColorStateList.valueOf(Color.RED)
                                } else {
                                    // API 21 以下创建自定义进度条 drawable
                                    val progressDrawable = android.graphics.drawable.LayerDrawable(
                                        arrayOf(
                                            android.graphics.drawable.GradientDrawable().apply {
                                                setColor(Color.parseColor("#333333")) // 背景色
                                            },
                                            android.graphics.drawable.GradientDrawable().apply {
                                                setColor(Color.RED) // 进度色
                                            }
                                        )
                                    )
                                    progressDrawable.setId(0, android.R.id.background)
                                    progressDrawable.setId(1, android.R.id.progress)
                                    this.progressDrawable = progressDrawable
                                }
                            }
                            
                            // 设置进度条的布局参数
                            val progressBarParams = android.widget.LinearLayout.LayoutParams(
                                0,
                                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                                1.0f
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                                progressBarParams.marginEnd = 16
                            } else {
                                progressBarParams.rightMargin = 16
                            }
                            progressContainer.addView(progressBar, progressBarParams)

                            // 创建百分比文本
                            progressPercentText = TextView(activityContext).apply {
                                setTextColor(Color.BLACK)
                                text = "0%"
                                textSize = 14f
                                setPadding(0, 0, 0, 0)
                            }
                            
                            // 设置百分比文本的布局参数
                            val textParams = android.widget.LinearLayout.LayoutParams(
                                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                            progressContainer.addView(progressPercentText, textParams)
                            
                            addView(progressContainer, containerParams)
                        }

                        builder.setView(customLayout)
                        progressDialog = builder.create()
                        progressDialog?.window?.setBackgroundDrawable(ColorDrawable(Color.parseColor("#ffffff")))
                        progressDialog?.show()
                        Log.d("ImageGallerySaver", "进度条已显示")
                    } catch (e: Exception) {
                        Log.e("ImageGallerySaver", "显示进度条失败: ${e.message}", e)
                    } finally {
                        latch.countDown()
                    }
                }
                // 等待进度条显示完成（最多等待500ms）
                latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            } else {
                Log.e("ImageGallerySaver", "Activity 为 null，无法显示进度条")
            }

            val buffer = ByteArray(10240)
            var count = 0
            while (fileInputStream.read(buffer).also { count = it } > 0) {
                outputStream.write(buffer, 0, count)
                totalBytesRead += count

                // 更新进度（在主线程，限制更新频率，每5%更新一次）
                if (fileSize > 0) {
                    val progress = ((totalBytesRead * 100) / fileSize).toInt()
                    // 只在进度变化超过1%时更新，避免更新太频繁
                    if (progress != lastProgress && progress >= 0 && progress <= 100) {
                        lastProgress = progress
                        mainHandler.post {
                            progressBar?.progress = progress
                            progressPercentText?.text = "$progress%"
                        }
                    }
                }
            }

            outputStream.flush()
            outputStream.close()
            fileInputStream.close()

            // 关闭进度条
            mainHandler.post {
                try {
                    progressDialog?.dismiss()
                    progressDialog = null
                    progressBar = null
                    progressPercentText = null
                } catch (e: Exception) {
                    Log.e("ImageGallerySaver", "关闭进度条失败: ${e.message}")
                    progressDialog = null
                    progressBar = null
                    progressPercentText = null
                }
            }

            context!!.sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, fileUri))
            SaveResultModel(fileUri.toString().isNotEmpty(), fileUri.toString(), null).toHashMap()
        } catch (e: IOException) {
            // 发生错误时关闭进度条
            mainHandler.post {
                try {
                    progressDialog?.dismiss()
                    progressDialog = null
                    progressBar = null
                    progressPercentText = null
                } catch (ex: Exception) {
                    Log.e("ImageGallerySaver", "关闭进度条失败: ${ex.message}")
                    progressDialog = null
                    progressBar = null
                    progressPercentText = null
                }
            }
            SaveResultModel(false, null, e.toString()).toHashMap()
        }
    }

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        onAttachedToEngine(binding.applicationContext, binding.binaryMessenger)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        mainHandler.post {
            try {
                progressDialog?.dismiss()
                progressDialog = null
                progressBar = null
                progressPercentText = null
            } catch (e: Exception) {
                Log.e("ImageGallerySaver", "关闭进度条失败: ${e.message}")
                progressDialog = null
                progressBar = null
                progressPercentText = null
            }
        }
        applicationContext = null
        activity = null
        methodChannel!!.setMethodCallHandler(null);
        methodChannel = null;
    }

    private fun onAttachedToEngine(applicationContext: Context, messenger: BinaryMessenger) {
        this.applicationContext = applicationContext
        methodChannel = MethodChannel(messenger, "image_gallery_saver")
        methodChannel!!.setMethodCallHandler(this)
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        this.activity = binding.activity
        Log.d("ImageGallerySaver", "Activity 已附加")
    }

    override fun onDetachedFromActivity() {
        this.activity = null
        Log.d("ImageGallerySaver", "Activity 已分离")
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        this.activity = binding.activity
    }

    override fun onDetachedFromActivityForConfigChanges() {
        this.activity = null
    }

}

class SaveResultModel(
    var isSuccess: Boolean,
    var filePath: String? = null,
    var errorMessage: String? = null
) {
    fun toHashMap(): HashMap<String, Any?> {
        val hashMap = HashMap<String, Any?>()
        hashMap["isSuccess"] = isSuccess
        hashMap["filePath"] = filePath
        hashMap["errorMessage"] = errorMessage
        return hashMap
    }
}
