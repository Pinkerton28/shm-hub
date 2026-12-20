package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import org.json.JSONObject

@Composable
internal fun PaymentList(connection:ShmConnection,data:CloudData,query:String,done:(String)->Unit) {
    var sort by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<PaymentProvider?>(null) }
    val shown = remember(query,sort,data) {
        val filtered = data.providers.filter { it.name.contains(query,true) || it.title.contains(query,true) }
            .sortedBy { it.title.lowercase() }
        when (sort) {
            1 -> filtered.sortedBy { it.price }
            2 -> filtered.sortedByDescending { it.price }
            3 -> filtered.sortedByDescending { it.paid }
            4 -> filtered.sortedBy { it.paid }
            else -> filtered
        }
    }
    Pick("Сортировка",sort,providerSorts.indices.toList(),{ providerSorts[it] }) { sort=it }
    LazyColumn(Modifier.fillMaxSize()) {
        if (shown.isEmpty()) item { Caption("Нет платежных систем") }
        items(shown,key={ it.name }) { p ->
            Item(p.title,joinInfo(p.name,p.listing?.field("version").orEmpty()),when {
                p.needsUpdate -> "Обновление"
                p.base!=null -> "Настроено"
                p.paid -> "Куплена"
                p.price?.signum()==0 -> "Бесплатно"
                else -> p.price?.rubles().orEmpty()
            }) { selected=p }
        }
    }
    selected?.let { provider ->
        PaymentCard(connection,provider,data.login,{ selected=null },done)
    }
}

@Composable
private fun PaymentCard(connection:ShmConnection,provider:PaymentProvider,login:String,close:()->Unit,done:(String)->Unit) {
    var key by remember { mutableStateOf<String?>(null) }
    var purchase by remember { mutableStateOf<CloudChange?>(null) }
    HubOverlay(provider.title,close,false,secure=true) {
        val listing=provider.listing
        if (!listing?.field("description").isNullOrBlank()) Text(listing!!.field("description"))
        Group {
            FieldRow("ID",provider.name)
            if (listing!=null) {
                FieldRow("Версия",listing.field("version"))
                FieldRow("Автор",listing.field("author"))
            }
            if (provider.base!=null) FieldRow("Установленная версия",provider.base.field("version"))
        }
        when {
            provider.purchasable -> {
                if (login.isBlank()) Caption("Войдите в SHM Cloud для покупки")
                HubAction({ purchase=CloudChange.purchase(CloudAction.BUY,login,requireNotNull(listing)) },
                    Modifier.fillMaxWidth(),enabled=login.isNotBlank()) { Text("Купить · ${provider.price?.rubles()}") }
            }
            provider.fields.isEmpty() || !provider.paid && provider.price?.signum()!=0 -> Caption("Нет доступной схемы подключения")
            else -> {
                HubAction({ key=provider.name },Modifier.fillMaxWidth()) {
                    Text(when {
                        provider.needsUpdate -> "Обновить до ${listing?.field("version")}"
                        provider.base!=null -> "Основные настройки"
                        else -> "Подключить"
                    })
                }
                if (provider.base!=null) {
                    Label("Копии платежной системы")
                    Group {
                        provider.copies.forEach { id ->
                            Item(id,provider.config.child(id).field("name")) { key=id }
                        }
                    }
                    TextButton(onClick={ key=provider.nextKey }) { Text("Создать копию") }
                }
            }
        }
    }
    purchase?.let { ConfirmCloud(connection,it,{ purchase=null },done) }
    key?.let { PaymentEditor(connection,provider,it,{ key=null },done) }
}

@Composable
private fun PaymentEditor(connection:ShmConnection,p:PaymentProvider,key:String,close:()->Unit,done:(String)->Unit) {
    val copy = p.name!=key
    val existing = remember { p.config.optJSONObject(key) ?: JSONObject() }
    val parent = remember { p.base ?: JSONObject() }
    val fields = p.fields
    val overrides = remember {
        mutableStateListOf<String>().apply {
            if (key in p.copies) addAll(fields.filter { existing.has(it.key) }.map { it.key })
            else if (copy) addAll(listOf("name","show_for_client"))
        }
    }
    val values = remember { mutableStateMapOf<String,String>() }
    var removing by remember { mutableStateOf(false) }
    fun display(field:ProviderField):String {
        if (field.secret) return values[field.key].orEmpty()
        if (copy && field.key !in overrides) return field.display(parent)
        return values[field.key] ?: field.display(if (existing.has(field.key)) existing else parent)
    }
    if (removing) {
        ConfirmCloud(connection,CloudChange.provider(p.config,p.name,key,null,emptyList()),{ removing=false },done)
        return
    }
    RecordForm(connection,if (copy) key else p.title,false,false,close,done,{
        p.save(key,values,overrides.toSet())
    }) {
        if (copy) Caption("Выберите поля для переопределения. Остальные наследуются от основной настройки.")
        if (p.needsUpdate) Caption("Обновить до ${p.listing?.field("version")}")
        for (f in fields) {
            if (!f.visible { dep -> fields.find { it.key==dep }?.let(::display).orEmpty() }) continue
            val label=f.title+if (f.required) " *" else ""
            if (copy) {
                Flag("Переопределить · ${f.title}",f.key in overrides) {
                    if (it) overrides.add(f.key) else { overrides.remove(f.key); values.remove(f.key) }
                }
                if (f.key !in overrides) continue
            }
            val value=display(f)
            fun set(next:String) { values[f.key]=next }
            when (f.type) {
                "checkbox" -> Flag(label,value=="true") { set(it.toString()) }
                "select" -> Pick(label,value,f.options.keys.toList(),{ f.options[it] ?: it.ifBlank { "Выберите" } },::set)
                "multiselect" -> {
                    Label(label)
                    val selected=splitValues(value)
                    for ((option,title) in f.options) Flag(title,option in selected) {
                        set((if (it) selected+option else selected-option).joinToString(","))
                    }
                }
                else -> HubField(value,::set,label=label,
                    placeholder={ Text(if (f.secret && existing.has(f.key)) "Оставить без изменения" else f.schema.field("placeholder")) },
                    keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,keyboardType=when {
                        f.secret -> KeyboardType.Password
                        f.type=="number" -> KeyboardType.Decimal
                        f.type=="url" -> KeyboardType.Uri
                        f.type=="email" -> KeyboardType.Email
                        else -> KeyboardType.Text
                    }),visualTransformation=if (f.secret) PasswordVisualTransformation() else VisualTransformation.None)
            }
            if (f.schema.field("helpText").isNotBlank()) Caption(f.schema.field("helpText"))
        }
        if (key in p.copies) TextButton(onClick={ removing=true }) { Text("Удалить копию",color=colors.error) }
    }
}
