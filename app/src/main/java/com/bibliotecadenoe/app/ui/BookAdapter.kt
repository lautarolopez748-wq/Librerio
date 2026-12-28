package com.bibliotecadenoe.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.bibliotecadenoe.app.R
import com.bibliotecadenoe.app.data.Book
import com.bibliotecadenoe.app.databinding.ItemBookBinding

class BookAdapter(
    private val onClick: (Book) -> Unit
) : RecyclerView.Adapter<BookAdapter.BookViewHolder>() {

    private val items = mutableListOf<Book>()

    fun submitList(newItems: List<Book>, reset: Boolean = false) {
        if (reset) {
            if (items == newItems) return
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
            return
        }
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    fun clear() {
        items.clear()
        notifyDataSetChanged()
    }

    fun getItems(): List<Book> = items.toList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BookViewHolder {
        val binding = ItemBookBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return BookViewHolder(binding)
    }

    override fun onBindViewHolder(holder: BookViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class BookViewHolder(private val binding: ItemBookBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(book: Book) {
            binding.bookTitle.text = book.title
            binding.bookCategories.text = book.categories.joinToString(" • ").ifBlank { "Sin categoría" }
            binding.bookDescription.text = book.description.ifBlank { "Sin descripción disponible." }
            binding.bookDate.text = book.published

            binding.bookCover.load(book.coverUrl) {
                crossfade(true)
                placeholder(R.drawable.cover_placeholder)
                error(R.drawable.cover_placeholder)
            }

            binding.root.setOnClickListener { onClick(book) }
        }
    }
}
