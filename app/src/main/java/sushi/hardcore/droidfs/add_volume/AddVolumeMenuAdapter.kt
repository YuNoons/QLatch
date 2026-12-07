package sushi.hardcore.droidfs.add_volume

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import sushi.hardcore.droidfs.R

/**
 * Adapter for the "+" menu of the main screen: shows each action with an
 * icon, a clear title and a one-line description of what will happen,
 * so the names "volume", "folder" and "file" can never be confused.
 */
class AddVolumeMenuAdapter(private val context: Context, val items: List<MenuAction>) : BaseAdapter() {

    data class MenuAction(
        val action: Action,
        val titleResId: Int,
        val detailsResId: Int,
        val iconResId: Int,
    )

    private val inflater = LayoutInflater.from(context)

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): Any = items[position].action

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view: View = convertView ?: inflater.inflate(R.layout.view_menu_action, parent, false)
        val item = items[position]
        view.findViewById<TextView>(R.id.title).text = context.getString(item.titleResId)
        view.findViewById<TextView>(R.id.details).text = context.getString(item.detailsResId)
        view.findViewById<ImageView>(R.id.icon).setImageDrawable(
            ContextCompat.getDrawable(context, item.iconResId)
        )
        return view
    }
}
