package io.github.ts3mobile.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R

internal enum class UiIcon(
    @DrawableRes val resourceId: Int,
) {
    Server(R.drawable.ic_lucide_server),
    Channel(R.drawable.ic_lucide_hash),
    User(R.drawable.ic_lucide_user_round),
    Lock(R.drawable.ic_lucide_lock_keyhole),
    Eye(R.drawable.ic_lucide_eye),
    EyeOff(R.drawable.ic_lucide_eye_off),
    Connect(R.drawable.ic_lucide_plug),
    Power(R.drawable.ic_lucide_power),
    Volume(R.drawable.ic_lucide_volume_2),
    VolumeOff(R.drawable.ic_lucide_volume_x),
    Headphones(R.drawable.ic_lucide_headphones),
    Audio(R.drawable.ic_lucide_audio_lines),
    Mic(R.drawable.ic_lucide_mic),
    MicOff(R.drawable.ic_lucide_mic_off),
    FloatingPtt(R.drawable.ic_lucide_panel_top),
    Sliders(R.drawable.ic_lucide_sliders_horizontal),
    Settings(R.drawable.ic_settings),
    Users(R.drawable.ic_lucide_users_round),
    Activity(R.drawable.ic_lucide_activity),
    Check(R.drawable.ic_lucide_check),
    Current(R.drawable.ic_lucide_circle_check),
    ChevronDown(R.drawable.ic_lucide_chevron_down),
    ChevronRight(R.drawable.ic_lucide_chevron_right),
    Copy(R.drawable.ic_lucide_copy),
    Shield(R.drawable.ic_lucide_shield_check),
    Radio(R.drawable.ic_lucide_radio),
    ArrowRight(R.drawable.ic_lucide_arrow_right),
    Info(R.drawable.ic_lucide_info),
    Battery(R.drawable.ic_lucide_battery),
    Trash(R.drawable.ic_lucide_trash_2),
    History(R.drawable.ic_lucide_history),
    Chat(R.drawable.ic_lucide_message_circle),
    Search(R.drawable.ic_lucide_search),
    Folder(R.drawable.ic_folder),
    Archive(R.drawable.ic_archive),
    Download(R.drawable.ic_download),
    ExternalLink(R.drawable.ic_external_link),
    FileText(R.drawable.ic_file_text),
    Image(R.drawable.ic_image),
    Refresh(R.drawable.ic_refresh),
    Close(R.drawable.ic_close),
    ParentFolder(R.drawable.ic_parent_folder),
    Edit(R.drawable.ic_edit),
    Bookmark(R.drawable.ic_lucide_bookmark),
    More(R.drawable.ic_lucide_ellipsis),
    Add(R.drawable.ic_add),
    Poke(R.drawable.ic_poke),
    Away(R.drawable.ic_away),
    Star(R.drawable.ic_star),
    Car(R.drawable.ic_lucide_car),
    Bluetooth(R.drawable.ic_lucide_bluetooth),
}

@Composable
internal fun AppIcon(
    icon: UiIcon,
    contentDescription: String?,
    modifier: Modifier = Modifier.size(20.dp),
    tint: Color = LocalContentColor.current,
) {
    Icon(painterResource(icon.resourceId), contentDescription, modifier, tint)
}
