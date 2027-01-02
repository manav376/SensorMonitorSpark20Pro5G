package com.example.sensormonitor

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

class MonitorAdapter(
    private var items: List<MonitorItem>
) : RecyclerView.Adapter<MonitorAdapter.MonitorViewHolder>() {

    class MonitorViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val cardRoot: MaterialCardView = view.findViewById(R.id.cardRoot)
        val tvName: TextView = view.findViewById(R.id.tvSensorName)
        val tvBadge: TextView = view.findViewById(R.id.tvSensorBadge)
        val tvMeta: TextView = view.findViewById(R.id.tvSensorMeta)
        val tvValues: TextView = view.findViewById(R.id.tvSensorValues)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MonitorViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_sensor, parent, false)
        return MonitorViewHolder(view)
    }

    override fun onBindViewHolder(holder: MonitorViewHolder, position: Int) {
        val item = items[position]
        val ctx = holder.itemView.context

        holder.tvName.text = item.displayName
        holder.tvBadge.text = item.badge
        holder.tvMeta.text = item.meta
        holder.tvValues.text = item.valueText

        if (item.isSystem) {
            holder.cardRoot.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.card_bg_system))
            holder.cardRoot.strokeColor = ContextCompat.getColor(ctx, R.color.card_stroke_system)
            holder.tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
        } else {
            holder.cardRoot.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.card_bg))
            holder.cardRoot.strokeColor = ContextCompat.getColor(ctx, R.color.card_stroke)
            holder.tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent))
        }
    }

    override fun onBindViewHolder(
        holder: MonitorViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_VALUE)) {
            holder.tvValues.text = items[position].valueText
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun getItemCount(): Int = items.size

    fun updateList(newItems: List<MonitorItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun updateValue(index: Int, newValue: String) {
        if (index in items.indices && items[index].valueText != newValue) {
            items[index].valueText = newValue
            notifyItemChanged(index, PAYLOAD_VALUE)
        }
    }

    companion object {
        private const val PAYLOAD_VALUE = "value_update"
    }
}
