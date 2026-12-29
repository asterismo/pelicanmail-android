/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.File

/** La libreta, en los mismos archivos que el escritorio: «libreta» y «direcciones». */
class AddressBook(private val dir: File) {
    data class Group(val name: String, val members: List<String>)

    data class Suggestion(val label: String, val insert: String)

    data class Content(
        val contacts: List<Address> = emptyList(),
        val groups: List<Group> = emptyList(),
        /** Las que se fueron juntando de los mensajes, sin las que ya son contactos. */
        val known: List<Address> = emptyList(),
    ) {
        fun contact(email: String): Address? = contacts.firstOrNull { it.email.equals(email, ignoreCase = true) }

        fun addresses(g: Group): String = g.members.joinToString(", ") { (contact(it) ?: Address("", it)).toString() }

        /** Primero los grupos, después los contactos y al final las conocidas. */
        fun complete(text: String, max: Int = 6): List<Suggestion> {
            val needle = MessageFilter.fold(text.trim())
            if (needle.length < 2) return emptyList()
            fun hit(s: String) = MessageFilter.fold(s).let { it.startsWith(needle) || " $needle" in it || "@$needle" in it || ".$needle" in it }
            val g = groups.asSequence().filter { hit(it.name) && it.members.isNotEmpty() }.map { Suggestion(it.name, addresses(it)) }
            val a = (contacts.asSequence() + known.asSequence()).filter { hit(it.name) || hit(it.email) }.map { Suggestion(it.toString(), it.toString()) }
            return (g + a).take(max).toList()
        }
    }

    private val bookFile = File(dir, "libreta")
    private val knownFile = File(dir, "direcciones")

    @Volatile
    var content = load()
        private set

    fun reload() {
        content = load()
    }

    private fun load(): Content {
        val kf = KeyFile.load(bookFile)
        val contacts = kf.groupNames.filter { it.startsWith("contacto") }
            .mapNotNull { g -> kf.string(g, "correo")?.takeIf { it.isNotEmpty() }?.let { Address(kf.string(g, "nombre").orEmpty(), it) } }
        val groups = kf.groupNames.filter { it.startsWith("grupo") }
            .mapNotNull { g -> kf.string(g, "nombre")?.takeIf { it.isNotEmpty() }?.let { Group(it, kf.list(g, "miembros").filter { m -> m.isNotEmpty() }) } }
        val known = if (knownFile.isFile) knownFile.readLines().filter { it.isNotBlank() }.mapNotNull { Address.parseList(it).firstOrNull() } else emptyList()
        return tidy(contacts, groups, known)
    }

    private fun tidy(contacts: List<Address>, groups: List<Group>, known: List<Address>): Content {
        val order = compareBy<Address> { MessageFilter.fold(it.display) }
        val c = contacts.distinctBy { it.email.lowercase() }.sortedWith(order)
        val have = c.map { it.email.lowercase() }.toSet()
        return Content(
            c, groups.sortedBy { MessageFilter.fold(it.name) },
            known.filter { '@' in it.email && it.email.lowercase() !in have }.distinctBy { it.email.lowercase() }.sortedWith(order),
        )
    }

    @Synchronized
    fun reload() {
        content = load()
    }

    /** Junta direcciones para completar la próxima vez. [own] son las de las cuentas, que no van. */
    @Synchronized
    fun learn(addresses: List<Address>, own: Set<String>) {
        val new = addresses.filter { Address.isValid(it.email) && it.email.lowercase() !in own }
        val byMail = content.known.associateBy { it.email.lowercase() }.toMutableMap()
        for (a in new) {
            val old = byMail[a.email.lowercase()]
            if (old == null || (old.name.isEmpty() && a.name.isNotEmpty())) byMail[a.email.lowercase()] = a
        }
        val next = tidy(content.contacts, content.groups, byMail.values.toList())
        if (next == content) return
        content = next
        saveKnown()
    }

    @Synchronized
    fun setContact(old: String?, contact: Address) {
        val c = content
        val rest = c.contacts.filterNot { it.email.equals(old, ignoreCase = true) || it.email.equals(contact.email, ignoreCase = true) }
        // Si cambió la dirección, también en los grupos.
        val groups = c.groups.map { g -> g.copy(members = g.members.map { if (it.equals(old, ignoreCase = true)) contact.email else it }.distinctBy { it.lowercase() }) }
        content = tidy(rest + contact, groups, c.known)
        saveBook()
    }

    @Synchronized
    fun removeContact(email: String) {
        val c = content
        val gone = c.contact(email) ?: return
        val groups = c.groups.map { g -> g.copy(members = g.members.filterNot { it.equals(email, ignoreCase = true) }) }
        content = tidy(c.contacts - gone, groups, c.known + gone)
        saveBook()
        saveKnown()
    }

    @Synchronized
    fun setGroup(old: String?, group: Group) {
        val c = content
        content = tidy(c.contacts, c.groups.filterNot { it.name == old || it.name == group.name } + group, c.known)
        saveBook()
    }

    @Synchronized
    fun removeGroup(name: String) {
        val c = content
        content = c.copy(groups = c.groups.filterNot { it.name == name })
        saveBook()
    }

    @Synchronized
    fun forgetKnown(email: String) {
        content = content.copy(known = content.known.filterNot { it.email.equals(email, ignoreCase = true) })
        saveKnown()
    }

    private fun saveBook() {
        val kf = KeyFile()
        content.contacts.forEachIndexed { i, a ->
            kf.set("contacto ${i + 1}", "nombre", a.name)
            kf.set("contacto ${i + 1}", "correo", a.email)
        }
        content.groups.forEachIndexed { i, g ->
            kf.set("grupo ${i + 1}", "nombre", g.name)
            kf.set("grupo ${i + 1}", "miembros", g.members)
        }
        kf.save(bookFile, "Libreta de direcciones de PelicanMail: contactos y grupos")
    }

    private fun saveKnown() {
        dir.mkdirs()
        // El escritorio lee contactos y conocidas por separado: acá van las conocidas nada más.
        KeyFile.writeAtomic(knownFile, content.known.joinToString("") { "$it\n" }.toByteArray())
    }
}
