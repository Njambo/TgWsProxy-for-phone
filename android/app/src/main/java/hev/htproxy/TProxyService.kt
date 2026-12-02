package hev.htproxy

// Тонкая оболочка из документации hev-socks5-tunnel (лицензия MIT,
// https://github.com/heiher/hev-socks5-tunnel): его нативные функции регистрируются
// именно под этим именем класса. Сама библиотека подключается на этапе сборки (AAR).
object TProxyService {
    external fun TProxyStartService(config_path: String, fd: Int): Boolean
    external fun TProxyStopService(): Boolean
    external fun TProxyIsRunning(): Boolean
    external fun TProxyGetStats(): LongArray

    init {
        System.loadLibrary("hev-socks5-tunnel")
    }
}
