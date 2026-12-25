@file:Suppress("DEPRECATION") // 좌우가 바뀌는 언어용 아이콘을 따로 쓰지 않음

package com.mbta.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Payment
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.StarHalf
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.VolumeMute
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** A2UI v1.0 기본 목록의 아이콘 이름 → 그림. 목록에 없는 이름이면 null. 대소문자와 `_` 는 구별하지 않음 */
internal fun a2uiIcon(name: String): ImageVector? = when (name.replace("_", "").lowercase()) {
    "accountcircle" -> Icons.Filled.AccountCircle
    "add" -> Icons.Filled.Add
    "arrowback" -> Icons.Filled.ArrowBack
    "arrowforward" -> Icons.Filled.ArrowForward
    "attachfile" -> Icons.Filled.AttachFile
    "calendartoday" -> Icons.Filled.CalendarToday
    "call" -> Icons.Filled.Call
    "camera" -> Icons.Filled.CameraAlt
    "check" -> Icons.Filled.Check
    "close" -> Icons.Filled.Close
    "delete" -> Icons.Filled.Delete
    "download" -> Icons.Filled.Download
    "edit" -> Icons.Filled.Edit
    "event" -> Icons.Filled.Event
    "error" -> Icons.Filled.Error
    "fastforward" -> Icons.Filled.FastForward
    "favorite" -> Icons.Filled.Favorite
    "favoriteoff" -> Icons.Filled.FavoriteBorder
    "folder" -> Icons.Filled.Folder
    "help" -> Icons.Filled.Help
    "home" -> Icons.Filled.Home
    "info" -> Icons.Filled.Info
    "locationon" -> Icons.Filled.LocationOn
    "lock" -> Icons.Filled.Lock
    "lockopen" -> Icons.Filled.LockOpen
    "mail" -> Icons.Filled.Mail
    "menu" -> Icons.Filled.Menu
    "morevert" -> Icons.Filled.MoreVert
    "morehoriz" -> Icons.Filled.MoreHoriz
    "notificationsoff" -> Icons.Filled.NotificationsOff
    "notifications" -> Icons.Filled.Notifications
    "pause" -> Icons.Filled.Pause
    "payment" -> Icons.Filled.Payment
    "person" -> Icons.Filled.Person
    "phone" -> Icons.Filled.Phone
    "photo" -> Icons.Filled.Photo
    "play" -> Icons.Filled.PlayArrow
    "print" -> Icons.Filled.Print
    "refresh" -> Icons.Filled.Refresh
    "rewind" -> Icons.Filled.FastRewind
    "search" -> Icons.Filled.Search
    "send" -> Icons.Filled.Send
    "settings" -> Icons.Filled.Settings
    "share" -> Icons.Filled.Share
    "shoppingcart" -> Icons.Filled.ShoppingCart
    "skipnext" -> Icons.Filled.SkipNext
    "skipprevious" -> Icons.Filled.SkipPrevious
    "star" -> Icons.Filled.Star
    "starhalf" -> Icons.Filled.StarHalf
    "staroff" -> Icons.Filled.StarBorder
    "stop" -> Icons.Filled.Stop
    "upload" -> Icons.Filled.Upload
    "visibility" -> Icons.Filled.Visibility
    "visibilityoff" -> Icons.Filled.VisibilityOff
    "volumedown" -> Icons.Filled.VolumeDown
    "volumemute" -> Icons.Filled.VolumeMute
    "volumeoff" -> Icons.Filled.VolumeOff
    "volumeup" -> Icons.Filled.VolumeUp
    "warning" -> Icons.Filled.Warning
    else -> null
}

/** SVG 경로 글(24×24 칸)로 그린 아이콘. 읽지 못하면 null */
internal fun a2uiPathIcon(path: String): ImageVector? = if (path.isBlank()) null else runCatching {
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(pathData = PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black))
        .build()
}.getOrNull()
