package sushi.hardcore.droidfs.adapters

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import sushi.hardcore.droidfs.BaseActivity
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.VolumeManager
import sushi.hardcore.droidfs.filesystems.EncryptedVolume

class VolumeAdapter(
    private val context: Context,
    private val volumeDatabase: VolumeDatabase,
    private val volumeManager: VolumeManager,
    private val allowSelection: Boolean,
    private val showReadOnly: Boolean,
    private val listener: Listener,
) : SelectableAdapter<VolumeData>(listener::onSelectionChanged) {
    private val inflater: LayoutInflater = LayoutInflater.from(context)
    lateinit var volumes: List<VolumeData>

    private val volumeObserver = object : VolumeManager.Observer {
        override fun onVolumeStateChanged(volume: VolumeData) {
            val idx = volumes.indexOf(volume)
            if (idx >= 0) {
                notifyItemChanged(idx)
            }
        }

        @SuppressLint("NotifyDataSetChanged")
        override fun onAllVolumesClosed() {
            notifyDataSetChanged()
        }
    }

    init {
        reloadVolumes()
        volumeManager.observe(volumeObserver)
    }

    fun destroy() {
        volumeManager.unobserve(volumeObserver)
    }

    interface Listener {
        fun onSelectionChanged(size: Int)
        fun onVolumeItemClick(volume: VolumeData, position: Int)
        fun onVolumeItemLongClick()
        fun onVolumeMenuClick(volume: VolumeData, position: Int, anchor: View)
    }

    override fun getItems(): List<VolumeData> = volumes

    private fun reloadVolumes() {
        volumes = if (showReadOnly) {
            volumeDatabase.getVolumes()
        } else {
            volumeDatabase.getVolumes().filter { v -> v.canWrite(context.filesDir.path) }
        }
    }

    override fun onItemClick(position: Int): Boolean {
        listener.onVolumeItemClick(volumes[position], position)
        return if (allowSelection) {
            super.onItemClick(position)
        } else {
            false
        }
    }

    override fun onItemLongClick(position: Int): Boolean {
        listener.onVolumeItemLongClick()
        return if (allowSelection) super.onItemLongClick(position) else false
    }

    fun onVolumeDataChanged(position: Int) {
        reloadVolumes()
        notifyItemChanged(position)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun refresh() {
        reloadVolumes()
        unSelectAll(false)
        notifyDataSetChanged()
    }

    inner class VolumeViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cardVolume: MaterialCardView = itemView.findViewById(R.id.card_volume)
        private val iconContainer: View = itemView.findViewById(R.id.volume_icon_container)
        private val imageIcon: ImageView = itemView.findViewById(R.id.image_icon)
        private val textVolumeName: TextView = itemView.findViewById(R.id.text_volume_name)
        private val textPath: TextView = itemView.findViewById(R.id.text_path)
        private val textInfo: TextView = itemView.findViewById(R.id.text_info)
        private val iconUnlocked: ImageView = itemView.findViewById(R.id.icon_unlocked)
        private val iconFingerprint: ImageView = itemView.findViewById(R.id.icon_fingerprint)
        private val buttonMenu: ImageButton = itemView.findViewById(R.id.btn_volume_menu)

        fun bind(position: Int) {
            val volume = volumes[position]
            buttonMenu.isVisible = allowSelection
            val isOpen = volumeManager.isOpen(volume)
            val isSelected = selectedItems.contains(position)

            textVolumeName.text = volume.shortName
            textPath.text = if (volume.isHidden) {
                context.getString(R.string.hidden_volume)
            } else {
                volume.name
            }

            iconUnlocked.isVisible = isOpen
            iconFingerprint.isVisible = volume.encryptedHash != null

            val engineName = context.getString(
                if (volume.type == EncryptedVolume.GOCRYPTFS_VOLUME_TYPE) {
                    R.string.gocryptfs
                } else {
                    R.string.cryfs
                }
            )
            textInfo.text = when {
                volume.canWrite(context.filesDir.path) -> engineName
                volume.canRead(context.filesDir.path) -> context.getString(R.string.volume_type_read_only, engineName)
                else -> context.getString(R.string.volume_type_inaccessible, engineName)
            }

            val baseActivity = context as? BaseActivity
            val accent = baseActivity?.currentAccentColor() ?: Color.parseColor("#38BDF8")
            val accentSoft = baseActivity?.currentAccentSoftColor()
                ?: ColorUtils.setAlphaComponent(accent, 38)

            iconContainer.backgroundTintList = ColorStateList.valueOf(accentSoft)
            imageIcon.imageTintList = ColorStateList.valueOf(accent)
            iconUnlocked.imageTintList = ColorStateList.valueOf(accent)
            iconFingerprint.imageTintList = ColorStateList.valueOf(accent)

            if (isSelected) {
                cardVolume.strokeWidth = (2 * context.resources.displayMetrics.density).toInt()
                cardVolume.strokeColor = accent
            } else if (isOpen) {
                cardVolume.strokeWidth = (1.5f * context.resources.displayMetrics.density).toInt()
                cardVolume.strokeColor = ColorUtils.setAlphaComponent(accent, 140)
            } else {
                cardVolume.strokeWidth = (1 * context.resources.displayMetrics.density).toInt()
                cardVolume.strokeColor = ColorUtils.setAlphaComponent(accent, 32)
            }

            buttonMenu.setOnClickListener { anchor ->
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    listener.onVolumeMenuClick(volumes[position], position, anchor)
                }
            }
            setSelectable(cardVolume, layoutPosition)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val view: View = inflater.inflate(R.layout.adapter_volume, parent, false)
        return VolumeViewHolder(view)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        (holder as VolumeViewHolder).bind(position)
    }
}