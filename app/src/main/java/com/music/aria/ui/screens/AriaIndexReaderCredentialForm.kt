package com.music.aria.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.music.aria.data.catalog.metadata.AriaIndexCredentialVault
import com.music.aria.data.catalog.metadata.isValidAriaIndexReaderToken
import com.music.aria.data.catalog.metadata.ariaGatewayOrigin
import com.music.aria.data.catalog.metadata.AriaIndexGatewayClient
import com.music.aria.data.catalog.metadata.AriaGatewayLoginResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Device-local optional credential; no stored secret is ever projected into the UI. */
@Composable
internal fun AriaIndexReaderCredentialForm() {
    val origin=ariaGatewayOrigin()
    if(origin!=null){AriaIndexGatewayLoginForm(origin);return}
    val context = LocalContext.current
    val vault = remember(context) { AriaIndexCredentialVault(context) }
    val scope = rememberCoroutineScope()
    var configured by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(vault) { configured = withContext(Dispatchers.IO) { vault.configured() } }

    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp)) {
        Text("Aria-Index", style = MaterialTheme.typography.titleMedium)
        Text(
            if (configured) "Credencial de leitura cadastrada."
            else "Sem credencial de atualização remota.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "Use apenas o token fine-grained de leitura do repositório privado Aria-Index. " +
                "O índice local permanece disponível sem este token; a descoberta exige autorização MusicBrainz.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = input, onValueChange = { input = it.take(256) },
            modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
            label = { Text("Token de leitura") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        )
        Row {
            TextButton(
                enabled = !busy && isValidAriaIndexReaderToken(input.trim()),
                onClick = {
                    val secret = input.trim()
                    input = ""
                    busy = true
                    message = null
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) { vault.store(secret) }
                            if (saved) configured = true
                            message = if (saved) "Credencial salva." else "Não foi possível salvar com segurança."
                        } finally { busy = false }
                    }
                },
            ) { Text("Salvar") }
            TextButton(
                enabled = !busy && configured,
                onClick = {
                    busy = true
                    input = ""
                    message = null
                    scope.launch {
                        try {
                            val cleared = withContext(Dispatchers.IO) { vault.clear() }
                            if (cleared) configured = false
                            message = if (cleared) "Atualização remota desativada." else "Não foi possível remover."
                        } finally { busy = false }
                    }
                },
            ) { Text("Remover") }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun AriaIndexGatewayLoginForm(origin:String){
    val context=LocalContext.current
    val vault=remember(context){AriaIndexCredentialVault(context)}
    val scope=rememberCoroutineScope()
    var connected by remember{mutableStateOf(false)}
    var username by remember{mutableStateOf("")}
    var password by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(vault){connected=withContext(Dispatchers.IO){vault.readGateway()!=null}}
    Column(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=12.dp)){
        Text("Aria Index",style=MaterialTheme.typography.titleMedium)
        Text(if(connected)"Conectado ao catálogo." else "Entre para acessar o catálogo completo.",style=MaterialTheme.typography.bodySmall)
        if(!connected){
            OutlinedTextField(value=username,onValueChange={username=it.take(128)},modifier=Modifier.fillMaxWidth(),
                singleLine=true,enabled=!busy,label={Text("Usuário")},keyboardOptions=KeyboardOptions(autoCorrectEnabled=false))
            OutlinedTextField(value=password,onValueChange={password=it.take(512)},modifier=Modifier.fillMaxWidth(),
                singleLine=true,enabled=!busy,label={Text("Senha")},visualTransformation=PasswordVisualTransformation(),
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password,autoCorrectEnabled=false))
            TextButton(enabled=!busy&&username.isNotBlank()&&password.isNotEmpty(),onClick={
                val user=username;val secret=password
                password="";busy=true;message=null
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){AriaIndexGatewayClient(origin,{true}).login(user,secret)}
                        when(result){
                            is AriaGatewayLoginResult.Success->{
                                connected=withContext(Dispatchers.IO){vault.storeGateway(result.session)}
                                if(connected)username=""
                                message=if(connected)"Catálogo liberado." else "Não foi possível salvar a sessão."
                            }
                            AriaGatewayLoginResult.Invalid->message="Usuário ou senha incorretos."
                            AriaGatewayLoginResult.RateLimited->message="Aguarde um momento antes de tentar novamente."
                            AriaGatewayLoginResult.Unavailable->message="Não foi possível conectar. Tente novamente."
                        }
                    }finally{busy=false}
                }
            }){Text(if(busy)"Conectando…" else "Entrar")}
        }else{
            TextButton(enabled=!busy,onClick={
                busy=true;message=null
                scope.launch{
                    try{val cleared=withContext(Dispatchers.IO){vault.clearGateway()};if(cleared)connected=false
                        message=if(cleared)null else "Não foi possível sair. Tente novamente."
                    }finally{busy=false}
                }
            }){Text("Sair")}
        }
        message?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
    }
}
