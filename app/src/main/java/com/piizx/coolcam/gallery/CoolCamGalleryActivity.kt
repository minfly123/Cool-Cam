package com.piizx.coolcam.gallery

import android.content.ContentUris
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.piizx.coolcam.databinding.ActivityGalleryBinding
import com.piizx.coolcam.databinding.ItemGalleryMediaBinding

class CoolCamGalleryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGalleryBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.rvCoolCamGallery.layoutManager = GridLayoutManager(this, 3)
        val items = loadCoolCamMedia()
        binding.tvEmptyGallery.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.rvCoolCamGallery.adapter = GalleryAdapter(items) { item ->
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(item.uri, if (item.isVideo) "video/*" else "image/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }
    }

    private fun loadCoolCamMedia(): List<MediaItem> {
        val results = mutableListOf<MediaItem>()

        fun queryCollection(collection: android.net.Uri, isVideo: Boolean) {
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME
            )
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("%CoolCam%")

            contentResolver.query(
                collection,
                projection,
                selection,
                args,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "CoolCam"
                    val uri = ContentUris.withAppendedId(collection, id)
                    results.add(MediaItem(uri, name, isVideo))
                }
            }
        }

        val imageUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val videoUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        queryCollection(imageUri, isVideo = false)
        queryCollection(videoUri, isVideo = true)

        val liveVideos = results
            .filter { it.isVideo && it.name.endsWith("_LIVE.mp4", ignoreCase = true) }
            .associateBy { it.name.removeSuffix("_LIVE.mp4") }
        return results
            .filterNot { it.isVideo && it.name.endsWith("_LIVE.mp4", ignoreCase = true) }
            .map { item ->
                if (item.isVideo) item
                else {
                    val baseName = item.name.removeSuffix(".jpg").removeSuffix(".jpeg")
                    item.copy(motionUri = liveVideos[baseName]?.uri)
                }
            }
    }

    private class GalleryAdapter(
        private val items: List<MediaItem>,
        private val onClick: (MediaItem) -> Unit
    ) : RecyclerView.Adapter<GalleryAdapter.VH>() {

        class VH(val itemBinding: ItemGalleryMediaBinding) : RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemGalleryMediaBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.itemBinding.imgThumb.setImageURI(item.uri)
            holder.itemBinding.tvMediaBadge.text = when {
                item.motionUri != null || item.name.endsWith("MP.jpg", ignoreCase = true) -> "LIVE"
                item.isVideo -> "VID"
                else -> "IMG"
            }
            holder.itemBinding.root.setOnClickListener { onClick(item) }
            holder.itemBinding.root.setOnLongClickListener {
                val motion = item.motionUri
                if (motion != null) {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(motion, "video/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    holder.itemBinding.root.context.startActivity(intent)
                    true
                } else false
            }
        }

        override fun getItemCount(): Int = items.size
    }
}
