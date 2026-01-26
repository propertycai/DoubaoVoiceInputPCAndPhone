package com.remoteinput

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

data class PcInfo(
    val id: String,
    val name: String,
    val ip: String,
    var selected: Boolean = false
)

class PcAdapter : RecyclerView.Adapter<PcAdapter.ViewHolder>() {
    
    private var pcs: List<PcInfo> = emptyList()
    
    fun setPcs(newPcs: List<PcInfo>) {
        pcs = newPcs
        notifyDataSetChanged()
    }
    
    fun getSelectedPcs(): List<String> {
        return pcs.filter { it.selected }.map { it.id }
    }
    
    fun selectAll() {
        pcs.forEach { it.selected = true }
        notifyDataSetChanged()
    }
    
    fun deselectAll() {
        pcs.forEach { it.selected = false }
        notifyDataSetChanged()
    }
    
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_pc, parent, false)
        return ViewHolder(view)
    }
    
    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val pc = pcs[position]
        holder.tvName.text = pc.name
        holder.tvId.text = pc.id.substring(0, minOf(8, pc.id.length))
        holder.cbSelect.isChecked = pc.selected
        
        holder.cbSelect.setOnCheckedChangeListener { _, isChecked ->
            pc.selected = isChecked
        }
        
        holder.itemView.setOnClickListener {
            pc.selected = !pc.selected
            holder.cbSelect.isChecked = pc.selected
        }
    }
    
    override fun getItemCount() = pcs.size
    
    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvName: TextView = view.findViewById(R.id.tv_name)
        val tvId: TextView = view.findViewById(R.id.tv_id)
        val cbSelect: CheckBox = view.findViewById(R.id.cb_select)
    }
}
