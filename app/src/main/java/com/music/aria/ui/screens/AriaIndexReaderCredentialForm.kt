package com.music.aria.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.AriaIndexCredentialVault
import com.music.aria.data.catalog.metadata.ariaGatewayOrigin
import com.music.aria.data.catalog.metadata.AriaIndexGatewayClient
import com.music.aria.data.catalog.metadata.AriaGatewayLoginResult
import com.music.aria.ui.components.NativeProviderFormPrimaryAction
import com.music.aria.ui.components.NativeProviderFormSecondaryAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A dedicated Providers account page; no passwords are persisted or restored into the fields. */
@Composable
internal fun AriaIndexReaderCredentialForm() {
    val context=LocalContext.current
    val origin=ariaGatewayOrigin()
    val vault=remember(context){AriaIndexCredentialVault(context)}
    val revision by AriaIndexCredentialVault.changes.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    var connected by remember{mutableStateOf<Boolean?>(null)}
    var username by remember{mutableStateOf("")}
    var password by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var feedback by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(vault,revision){connected=withContext(Dispatchers.IO){vault.readGateway()!=null}}
    fun login(){
        if(origin==null||busy||username.isBlank()||password.isEmpty())return
        val user=username;val secret=password
        password="";busy=true;feedback=null
        scope.launch{
            try{
                when(val result=withContext(Dispatchers.IO){AriaIndexGatewayClient(origin,{true}).login(user,secret)}){
                    is AriaGatewayLoginResult.Success->{
                        val saved=withContext(Dispatchers.IO){vault.storeGateway(result.session)}
                        if(saved){connected=true;username=""}
                        else feedback="Não foi possível salvar a sessão."
                    }
                    AriaGatewayLoginResult.Invalid->feedback="Usuário ou senha incorretos."
                    AriaGatewayLoginResult.RateLimited->feedback="Aguarde um momento antes de tentar novamente."
                    AriaGatewayLoginResult.Unavailable->feedback="Não foi possível conectar. Tente novamente."
                }
            }finally{busy=false}
        }
    }
    fun logout(){
        if(busy)return
        busy=true;feedback=null
        scope.launch{
            try{
                val cleared=withContext(Dispatchers.IO){vault.clearGateway()}
                if(cleared){connected=false;username="";password=""}
                else feedback="Não foi possível desconectar."
            }finally{busy=false}
        }
    }
    SettingsGroupSurface(modifier=Modifier.padding(horizontal=16.dp)){
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            AriaIndexAccountFields(connected,origin!=null,username,password,busy,feedback,
                onUsernameChange={username=it.take(128)},onPasswordChange={password=it.take(512)},onLogin=::login,onLogout=::logout)
        }
    }
}

@Composable
internal fun AriaIndexAccountFields(
    connected:Boolean?,configured:Boolean,username:String,password:String,busy:Boolean,feedback:String?,
    onUsernameChange:(String)->Unit,onPasswordChange:(String)->Unit,onLogin:()->Unit,onLogout:()->Unit,
){
    when{
        !configured->Text("Catálogo indisponível nesta versão.",style=MaterialTheme.typography.bodyMedium)
        connected==null->Text("Verificando conexão…",style=MaterialTheme.typography.bodyMedium)
        connected==true->{
            Text("Conectado ao catálogo",style=MaterialTheme.typography.bodyMedium,
                modifier=Modifier.testTag("providers-aria-index-connected"))
            NativeProviderFormSecondaryAction(label="Desconectar conta",onClick=onLogout,enabled=!busy)
        }
        else->{
            ProviderInlineField(label="Usuário",value=username,onValueChange=onUsernameChange,enabled=!busy)
            ProviderInlineField(label="Senha",value=password,onValueChange=onPasswordChange,enabled=!busy,secret=true)
            NativeProviderFormPrimaryAction(label="Entrar",onClick=onLogin,
                enabled=!busy&&username.isNotBlank()&&password.isNotEmpty(),loading=busy,
                tag="providers-aria-index-sign-in")
        }
    }
    feedback?.let{Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
}
