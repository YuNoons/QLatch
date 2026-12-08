package sushi.hardcore.droidfs.adapters

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil3.Image
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.BitmapFactoryDecoder
import coil3.decode.Decoder
import coil3.load
import coil3.request.Disposable
import com.google.android.material.card.MaterialCardView
import sushi.hardcore.droidfs.BaseActivity
import sushi.hardcore.droidfs.FileTypes
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.explorers.ExplorerElement
import sushi.hardcore.droidfs.filesystems.Stat
import sushi.hardcore.droidfs.util.PathUtils
import java.text.DateFormat
import java.util.Locale

class ExplorerElementAdapter(
    val activity: AppCompatActivity,
    val thumbnailsLoader: ImageLoader?,
    private val animateThumbnails: Boolean,
    private val listener: Listener,
) : SelectableAdapter<ExplorerElement>(listener::onSelectionChanged) {
    val dateFormat: DateFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
    var explorerElements = listOf<ExplorerElement>()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value
            notifyDataSetChanged()
        }
    var isUsingListLayout = true
    var loadThumbnails = true
    private var iconImage: Image? = null
    private var iconVideo: Image? = null

    init {
        if (thumbnailsLoader != null) {
            iconImage = AppCompatResources.getDrawable(activity, R.drawable.icon_file_image)?.asImage()
            iconVideo = AppCompatResources.getDrawable(activity, R.drawable.icon_file_video)?.asImage()
        }
    }

    interface Listener {
        fun onSelectionChanged(size: Int)
        fun onExplorerElementClick(position: Int)
        fun onExplorerElementLongClick(position: Int): Boolean
        fun onQuickExternalOpenClick(position: Int) {}
    }

    override fun getItems(): List<ExplorerElement> = explorerElements

    override fun toggleSelection(position: Int): Boolean {
        return if (!explorerElements[position].isParentFolder) {
            super.toggleSelection(position)
        } else {
            false
        }
    }

    override fun onItemClick(position: Int): Boolean {
        listener.onExplorerElementClick(position)
        return super.onItemClick(position)
    }

    override fun onItemLongClick(position: Int): Boolean {
        if (listener.onExplorerElementLongClick(position)) {
            return true
        }
        return super.onItemLongClick(position)
    }

    override fun isSelectable(position: Int): Boolean {
        return !explorerElements[position].isParentFolder
    }

    open class ExplorerElementViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textElementName by lazy {
            itemView.findViewById<TextView>(R.id.text_element_name)
        }
        protected val textElementSize: TextView by lazy {
            itemView.findViewById(R.id.text_element_size)
        }
        protected val textElementMtime: TextView by lazy {
            itemView.findViewById(R.id.text_element_mtime)
        }
        protected val icon: ImageView by lazy {
            itemView.findViewById(R.id.icon_element)
        }
        protected val iconContainer: View? by lazy {
            itemView.findViewById(R.id.icon_element_container)
        }
        protected val cardRoot: MaterialCardView? by lazy {
            itemView.findViewById(R.id.card_explorer_element)
        }
        protected val quickExternalBtn: ImageButton? by lazy {
            itemView.findViewById(R.id.btn_quick_external)
        }

        protected fun applyIconBadgeTint(color: Int) {
            iconContainer?.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 36))
            icon.imageTintList = ColorStateList.valueOf(color)
        }

        protected fun clearIconTint() {
            icon.imageTintList = null
            iconContainer?.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        }

        protected fun applyCardSelectionStyle(isSelected: Boolean) {
            val adapter = bindingAdapter as? ExplorerElementAdapter ?: return
            val baseActivity = adapter.activity as? BaseActivity
            val accent = baseActivity?.currentAccentColor() ?: Color.parseColor("#38BDF8")
            val density = adapter.activity.resources.displayMetrics.density
            cardRoot?.let { card ->
                if (isSelected) {
                    card.strokeWidth = (2 * density).toInt()
                    card.strokeColor = accent
                } else {
                    card.strokeWidth = (1 * density).toInt()
                    card.strokeColor = ColorUtils.setAlphaComponent(accent, 28)
                }
            }
        }

        open fun bind(explorerElement: ExplorerElement, position: Int) {
            textElementName.text = explorerElement.name
            val clickTarget: View = cardRoot ?: itemView
            (bindingAdapter as ExplorerElementAdapter?)?.setSelectable(clickTarget, position)
        }
    }

    open class RegularElementViewHolder(itemView: View) : ExplorerElementViewHolder(itemView) {
        open fun bind(explorerElement: ExplorerElement, position: Int, isSelected: Boolean) {
            super.bind(explorerElement, position)
            textElementSize.text = PathUtils.formatSize(explorerElement.stat.size)
            (bindingAdapter as ExplorerElementAdapter?)?.let {
                textElementMtime.text = it.dateFormat.format(explorerElement.stat.mTime)
            }
            applyCardSelectionStyle(isSelected)
        }
    }

    class FileViewHolder(itemView: View) : RegularElementViewHolder(itemView) {
        companion object {
            private val bitmapDecoderFactory = Decoder.Factory { result, options, _ ->
                BitmapFactoryDecoder(result.source, options)
            }
            private val COLOR_PDF = Color.parseColor("#F43F5E")
            private val COLOR_IMAGE = Color.parseColor("#10B981")
            private val COLOR_VIDEO = Color.parseColor("#8B5CF6")
            private val COLOR_AUDIO = Color.parseColor("#EC4899")
            private val COLOR_TEXT = Color.parseColor("#F59E0B")
            private val COLOR_UNKNOWN = Color.parseColor("#64748B")
        }

        private var thumbnailLoadingTask: Disposable? = null

        fun cancelThumbnailLoading() {
            thumbnailLoadingTask?.dispose()
        }

        private fun setThumbnailOrDefaultIcon(
            fullPath: String,
            defaultIconId: Int,
            placeholder: Image?,
            static: Boolean,
            fallbackTint: Int,
        ): Disposable? {
            val adapter = (bindingAdapter as ExplorerElementAdapter?)!!
            return if (adapter.loadThumbnails && adapter.thumbnailsLoader != null) {
                clearIconTint()
                icon.load(fullPath, adapter.thumbnailsLoader) {
                    placeholder(placeholder)
                    if (static) {
                        decoderFactory(bitmapDecoderFactory)
                        memoryCacheKeyExtra("static", "true")
                    }
                }
            } else {
                icon.setImageResource(defaultIconId)
                applyIconBadgeTint(fallbackTint)
                null
            }
        }

        override fun bind(explorerElement: ExplorerElement, position: Int, isSelected: Boolean) {
            super.bind(explorerElement, position, isSelected)
            cancelThumbnailLoading()
            val adapter = bindingAdapter as ExplorerElementAdapter
            val baseActivity = adapter.activity as? BaseActivity
            val accent = baseActivity?.currentAccentColor() ?: Color.parseColor("#38BDF8")

            quickExternalBtn?.let { btn ->
                btn.isVisible = adapter.selectedItems.isEmpty()
                btn.imageTintList = ColorStateList.valueOf(accent)
                btn.setOnClickListener {
                    val pos = bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        adapter.listener.onQuickExternalOpenClick(pos)
                    }
                }
            }

            thumbnailLoadingTask = when {
                FileTypes.isImage(explorerElement.name) -> {
                    setThumbnailOrDefaultIcon(
                        explorerElement.fullPath,
                        R.drawable.icon_file_image,
                        adapter.iconImage,
                        !adapter.animateThumbnails,
                        COLOR_IMAGE,
                    )
                }
                FileTypes.isVideo(explorerElement.name) -> {
                    setThumbnailOrDefaultIcon(
                        explorerElement.fullPath,
                        R.drawable.icon_file_video,
                        adapter.iconVideo,
                        false,
                        COLOR_VIDEO,
                    )
                }
                else -> {
                    val (iconRes, tint) = when {
                        FileTypes.isText(explorerElement.name) -> Pair(R.drawable.icon_file_text, COLOR_TEXT)
                        FileTypes.isPDF(explorerElement.name) -> Pair(R.drawable.icon_file_pdf, COLOR_PDF)
                        FileTypes.isAudio(explorerElement.name) -> Pair(R.drawable.icon_file_audio, COLOR_AUDIO)
                        else -> Pair(R.drawable.icon_file_unknown, COLOR_UNKNOWN)
                    }
                    icon.setImageResource(iconRes)
                    applyIconBadgeTint(tint)
                    null
                }
            }
        }
    }

    class DirectoryViewHolder(itemView: View) : RegularElementViewHolder(itemView) {
        override fun bind(explorerElement: ExplorerElement, position: Int, isSelected: Boolean) {
            super.bind(explorerElement, position, isSelected)
            quickExternalBtn?.isVisible = false
            icon.setImageResource(R.drawable.icon_folder)
            val adapter = bindingAdapter as? ExplorerElementAdapter
            val accent = (adapter?.activity as? BaseActivity)?.currentAccentColor()
                ?: Color.parseColor("#38BDF8")
            applyIconBadgeTint(accent)
        }
    }

    class ParentFolderViewHolder(itemView: View) : ExplorerElementViewHolder(itemView) {
        override fun bind(explorerElement: ExplorerElement, position: Int) {
            super.bind(explorerElement, position)
            quickExternalBtn?.isVisible = false
            textElementSize.text = ""
            textElementMtime.setText(R.string.parent_folder)
            icon.setImageResource(R.drawable.icon_folder)
            val adapter = bindingAdapter as? ExplorerElementAdapter
            val accent = (adapter?.activity as? BaseActivity)?.currentAccentColor()
                ?: Color.parseColor("#38BDF8")
            applyIconBadgeTint(accent)
            applyCardSelectionStyle(false)
        }
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (holder is FileViewHolder) {
            holder.cancelThumbnailLoading()
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val view = activity.layoutInflater.inflate(
            if (isUsingListLayout) {
                R.layout.adapter_explorer_element_list
            } else {
                R.layout.adapter_explorer_element_grid
            },
            parent,
            false
        )
        return when (viewType) {
            Stat.S_IFREG -> FileViewHolder(view)
            Stat.S_IFDIR -> DirectoryViewHolder(view)
            Stat.PARENT_FOLDER_TYPE -> ParentFolderViewHolder(view)
            else -> throw IllegalArgumentException()
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val element = explorerElements[position]
        if (element.isParentFolder) {
            (holder as ParentFolderViewHolder).bind(element, position)
        } else {
            (holder as RegularElementViewHolder).bind(element, position, selectedItems.contains(position))
        }
    }

    override fun getItemViewType(position: Int): Int {
        return explorerElements[position].stat.type
    }
}