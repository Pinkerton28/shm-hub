package dev.pinkerton.shmhub

const val libraryPage = "Настройки/Шаблоны"
const val cloudPage = "SHM Cloud"
const val defaultSyntax = "Template Toolkit"

enum class Access(val title: String) { READ("Чтение"), EDIT("Редактирование") }
enum class InputKind(val title: String) {
    TEXT("Строка"), AREA("Многострочный текст"), NUMBER("Число"), DATE("Дата"),
    USER("Выбор пользователя"), LIST("Список"), FLAG("Флажок")
}

data class Parameter(
    val key: String, val label: String, val kind: InputKind = InputKind.TEXT,
    val initial: String = "", val options: List<String> = emptyList(),
    val required: Boolean = false, val hint: String = ""
) {
    fun check() {
        require(key.matches(Regex("[a-zA-Z_][a-zA-Z0-9_]*"))) { "Проверьте ключ параметра" }
        require(label.isNotBlank()) { "Введите название поля" }
        if (kind == InputKind.LIST) {
            require(options.isNotEmpty()) { "Укажите варианты списка" }
            require(initial.isBlank() || initial in options) { "Начального значения нет в списке" }
        }
    }
}

data class TemplateMeta(
    val description: String = "",
    val tags: List<String> = emptyList(),
    val allowPublic: Boolean = false,
    val format: String = "Текст",
    val settings: String = "{}",
    val fields: List<Parameter> = emptyList()
)

data class Document(val text: String, val language: String = defaultSyntax, val meta: TemplateMeta = TemplateMeta())
data class Revision(val version: String, val note: String, val author: String, val doc: Document)
data class Link(val id: Int, val version: String, val tracking: Boolean = true, val baseVersion: String = version)
data class Publication(
    val id: Int, val owner: String, val path: String, val history: List<Revision>,
    val public: Boolean = false, val recipients: Map<String, Access> = emptyMap(),
    val ratings: Map<String, Int> = emptyMap(), val price: Int = 0, val updated: Long = 0,
    val buyers: Set<String> = emptySet(), val downloads: Int = 0,
    val marketPath: String = path,
    val description: String = history.first().doc.meta.description,
    val tags: List<String> = history.first().doc.meta.tags
) {
    val latest get() = history.first()
    fun canRead(login: String) = owner == login || login in recipients || login in buyers || public && price == 0
    fun canEdit(login: String) = owner == login || recipients[login] == Access.EDIT
    fun version(number: String) = requireNotNull(history.find { it.version == number }) { "Версия не найдена" }
}

fun validTemplatePath(path: String) = path.length in 1..160 &&
    path.split('/').all { it.matches(Regex("""[\p{L}\p{M}\p{N}_-]+""")) }

fun bump(version: String, part: Int = 2): String {
    val numbers = version.split('.').map { it.toLong() }.toMutableList()
    numbers[part]++
    for (index in part + 1..2) numbers[index] = 0
    return numbers.joinToString(".")
}

fun CatalogState.doc(path: String) = Document(templates.getValue(path),
    syntax[path] ?: defaultSyntax, metadata[path] ?: TemplateMeta())

fun CatalogState.write(path: String, doc: Document, link: Link? = links[path]): CatalogState {
    require(validTemplatePath(path)) { "Введите имя или путь вида каталог/имя без расширения" }
    return copy(
        templates = (templates - path) + (path to doc.text), syntax = syntax + (path to doc.language),
        metadata = metadata + (path to doc.meta),
        links = if (link == null) links - path else links + (path to link), drafts = drafts - path
    )
}

fun CatalogState.removeLocal(path: String): CatalogState {
    require(events.none { it.template == path }) { "Шаблон используется в событиях" }
    return copy(templates = templates - path, syntax = syntax - path, metadata = metadata - path,
        links = links - path, favorites = favorites - path, drafts = drafts - path)
}

fun CatalogState.moveLocal(path: String, to: String, clone: Boolean): CatalogState {
    require(to !in templates) { "Такой шаблон уже существует" }
    if (clone) return write(to, doc(path), null)
    val moved = removeLocal(path).write(to, doc(path), links[path])
    return moved.copy(
        favorites = if (path in favorites) moved.favorites + to else moved.favorites,
        drafts = drafts[path]?.let { moved.drafts + (to to it) } ?: moved.drafts
    )
}

data class DemoAccount(
    val login: String, val directory: CatalogState, val balance: Int = 1500,
    val renewal: Int = 0, val subscription: Boolean = false,
    val rates: Map<String, Pair<String, String>> = emptyMap(),
    val providers: Map<String, Map<String, String>> = emptyMap()
) {
    val email get() = "$login@example.test"
}

data class CloudState(
    val accounts: Map<String, DemoAccount>, val user: String,
    val entries: Map<Int, Publication>, val nextId: Int, val connected: Boolean = true, val sequence: Long = 0
) {
    val account get() = accounts.getValue(user)
    val local get() = account.directory
    fun update(next: DemoAccount): CloudState {
        require(next.login == user && next.balance >= 0) { "Недостаточно средств" }
        return copy(accounts = accounts + (user to next))
    }
    fun withLocal(next: CatalogState) = update(account.copy(directory = next))

    fun select(login: String): CloudState {
        require(login in accounts) { "Демоаккаунт не найден" }
        return copy(user = login, connected = true)
    }

    fun addAccount(login: String): CloudState {
        require(login.matches(Regex("[a-zA-Z][a-zA-Z0-9_-]{2,31}"))) { "Логин от 3 до 32 символов" }
        require(login !in accounts) { "Логин уже занят" }
        return copy(accounts = accounts + (login to DemoAccount(login, CatalogState()))).select(login)
    }

    fun readable(id: Int) = entries[id]?.takeIf { connected && it.canRead(user) }
    fun changed(path: String): Boolean {
        val link = local.links[path] ?: return false
        return link.tracking && readable(link.id)?.latest?.version?.let { it != link.version } == true
    }

    private fun replace(entry: Publication) = copy(entries = entries + (entry.id to entry))
    private fun owned(id: Int) = requireNotNull(entries[id]?.takeIf { connected && it.owner == user }) {
        "Только владелец может изменить доступ"
    }

    fun publishVersion(path: String, number: String, note: String, ownCopy: Boolean = false): CloudState {
        require(connected) { "Войдите в SHM Cloud" }
        require(number.matches(Regex("""[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}"""))) { "Версия должна иметь вид 1.0.0" }
        val link = if (ownCopy) null else local.links[path]
        val entry = link?.let { requireNotNull(readable(it.id)) { "Доступ отозван. Сохраните собственную копию" } }
        if (entry != null) {
            require(entry.canEdit(user)) { "У вас есть только право чтения" }
            require(entry.history.none { it.version == number }) { "Эта версия уже существует" }
            require(entry.latest.version == link.baseVersion) { "В облаке есть изменения. Сначала сравните версии" }
        } else {
            require(entries.values.none { it.owner == user && it.path == path }) { "Укажите другое имя для копии" }
        }
        val revision = Revision(number, note.trim(), user, local.doc(path))
        val updated = entry?.copy(history = listOf(revision) + entry.history, updated = sequence + 1,
            description = if (entry.owner == user) revision.doc.meta.description.ifBlank { entry.description } else entry.description,
            tags = if (entry.owner == user) revision.doc.meta.tags else entry.tags)
            ?: Publication(nextId, user, path, listOf(revision), updated = sequence + 1)
        return replace(updated).copy(sequence = sequence + 1, nextId = if (entry == null) nextId + 1 else nextId)
            .withLocal(local.copy(links = local.links + (path to Link(updated.id, number, link?.tracking ?: true))))
    }

    fun share(id: Int, public: Boolean, recipients: Map<String, Access>,
              description: String = owned(id).description, tags: List<String> = owned(id).tags,
              marketPath: String = owned(id).marketPath): CloudState {
        val entry = owned(id)
        require(validTemplatePath(marketPath)) { "Проверьте путь в Marketplace" }
        require(description.isNotBlank()) { "Добавьте описание и сохраните версию" }
        require(recipients.keys.all { it in accounts && it != user }) { "Проверьте получателя" }
        return replace(entry.copy(public = public, recipients = recipients.toMap(), description = description, tags = tags, marketPath = marketPath))
    }

    fun unpublish(id: Int): CloudState {
        val entry = owned(id)
        return replace(entry.copy(public = false))
    }

    fun importVersion(id: Int, number: String, path: String, overwrite: Boolean): CloudState {
        val entry = requireNotNull(readable(id)) { "Нет доступа к шаблону" }
        val rev = entry.version(number)
        require(path !in local.templates || overwrite) { "Такой шаблон уже есть. Подтвердите замену" }
        val linked = local.links[path]
        val base = if (entry.canEdit(user) && entry.latest.version != number) entry.latest.version else number
        val dir = local.write(path, rev.doc, Link(id, number, linked?.tracking ?: true, base))
        return replace(entry.copy(downloads = entry.downloads + if (entry.owner == user) 0 else 1)).withLocal(dir)
    }

    fun deleteVersion(id: Int, number: String?): CloudState {
        val entry = owned(id)
        if (number != null) entry.version(number)
        val keep = if (number == null) emptyList() else entry.history.filterNot { it.version == number }
        val updated = if (keep.isEmpty()) entries - id else entries + (id to entry.copy(history = keep))
        return copy(entries = updated, accounts = accounts.mapValues { (_, account) ->
            val links = account.directory.links.mapNotNull { (path, link) ->
                when {
                    link.id != id -> path to link
                    keep.isEmpty() -> null
                    link.baseVersion == number -> path to link.copy(baseVersion = keep.first().version)
                    else -> path to link
                }
            }.toMap()
            account.copy(directory = account.directory.copy(links = links))
        })
    }

    fun buy(id: Int): CloudState {
        val entry = entries.getValue(id)
        require(connected && entry.public && !entry.canRead(user)) { "Покупка недоступна" }
        return update(account.copy(balance = account.balance - entry.price))
            .replace(entry.copy(buyers = entry.buyers + user))
    }

    fun rate(id: Int, stars: Int): CloudState {
        val entry = requireNotNull(readable(id))
        require(stars in 1..5 && entry.public && entry.owner != user) { "Оценка недоступна" }
        return replace(entry.copy(ratings = entry.ratings + (user to stars)))
    }
}

fun demoCloud(): CloudState {
    val fields = listOf(
        Parameter("mode", "Действие", InputKind.LIST, "Просмотр одного",
            listOf("Просмотр одного", "Просмотр всех", "Применить для одного", "Применить для всех"), true),
        Parameter("partner_target", "Партнер", InputKind.USER),
        Parameter("confirm", "Подтверждаю изменение ставок", InputKind.FLAG, "false")
    )
    val author = CatalogState().write("partners/partner_tiers_all", Document(
        "{{# Пример формы пересчета #}}\n{{ mode }}\nПартнер: {{ partner_target }}",
        meta = TemplateMeta("Демонстрация формы партнерских уровней", listOf("партнеры"), fields = fields)
    ))
    val levels = listOf("0 | 5 | Уровень 1", "1 | 8 | Уровень 2", "3 | 10 | Уровень 3",
        "5 | 12 | Уровень 4", "10 | 15 | Уровень 5", "20 | 20 | Уровень 6")
    val partner = Document("{{# Демо партнерской программы #}}\n{{ tiers_text }}\nЛимит: {{ manual_cap }} ₽",
        meta = TemplateMeta(fields = listOf(
            Parameter("tiers_text", "Уровни партнерской программы", InputKind.AREA,
                initial = levels.joinToString("\n"), required = true,
                hint = "Одна строка на уровень. Через | укажите число оплативших рефералов, процент и название. Начните с нуля и увеличивайте порог в каждой строке."),
            Parameter("manual_cap", "Лимит учета ручных платежей", InputKind.NUMBER,
                initial = "5000", required = true,
                hint = "Ручные пополнения выше лимита не учитываются при расчете уровня. Укажите 0, чтобы исключить их полностью.")
        )))
    val other = CatalogState()
    fun example(id: Int, path: String, title: String, price: Int = 0) = Publication(
        id, "studio", path, listOf(Revision("1.0.0", "Первая версия", "studio",
            Document("{{# $title #}}\n{{ user.full_name }} · {{ user.balance }} ₽",
                meta = TemplateMeta(title, listOf("баланс"))))), public = true, price = price
    )
    val entries = listOf(example(1, "reports/balance", "Баланс пользователя"),
        example(2, "reports/month", "Ежемесячный отчет", 120),
        example(3, "notifications/trial", "Окончание пробного периода").copy(
            public = false, recipients = mapOf("atlas" to Access.READ)))
    val accounts = listOf(DemoAccount("atlas", author), DemoAccount("luna", other)).associateBy { it.login }
    val start = CloudState(accounts, "atlas", entries.associateBy { it.id }, 4)
    val first = start.withLocal(author.write("payment", Document("Платеж получен.",
        meta = TemplateMeta("Уведомление о платеже", listOf("платежи")))))
        .publishVersion("payment", "1.0.0", "Первая версия")
    val main = first.withLocal(first.local.write("payment", first.local.doc("payment").copy(
        text = "{{# Уведомление #}}\nПлатеж получен.\nБаланс {{ user.balance }} ₽")))
        .publishVersion("payment", "1.0.1", "Добавлен баланс")
    val shared = main.withLocal(main.local.write("partner_tiers", partner))
        .publishVersion("partner_tiers", "1.0.0", "Пример формы")
        .publishVersion("partner_tiers", "1.0.1", "Настройки уровней")
    val ref = shared.local.links.getValue("partner_tiers")
    return shared.share(ref.id, true, emptyMap(), "Демонстрация партнерских уровней",
        emptyList(), "непроверенные/partner_tiers")
}
