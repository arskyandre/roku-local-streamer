sub init()
    m.top.functionName = "discoverServer"
end sub

sub discoverServer()
    discoveryPort = 8765
    discoveryQuery = "ROKU_ANIME_DISCOVER|1"

    while true
        m.top.message = "Procurando o servidor na rede local..."
        udp = CreateObject("roDatagramSocket")
        port = CreateObject("roMessagePort")
        udp.SetMessagePort(port)
        udp.SetBroadcast(true)
        udp.NotifyReadable(true)

        bindAddress = CreateObject("roSocketAddress")
        bindAddress.SetPort(0)
        if not udp.SetAddress(bindAddress)
            udp.Close()
            Sleep(5000)
            continue while
        end if

        targetAddress = CreateObject("roSocketAddress")
        targetAddress.SetHostName("255.255.255.255")
        targetAddress.SetPort(discoveryPort)
        if not udp.SetSendToAddress(targetAddress)
            udp.Close()
            Sleep(5000)
            continue while
        end if

        udp.SendStr(discoveryQuery)
        event = Wait(3000, port)
        if event <> invalid and Type(event) = "roSocketEvent" and udp.IsReadable()
            response = udp.ReceiveStr(1024)
            data = ParseJson(response)
            if isValidDiscoveryResponse(data)
                m.top.serverUrl = data.base_url
                m.top.serverName = data.name
                m.top.message = "Conectado a: " + data.name
                udp.Close()
                return
            end if
        end if

        udp.Close()
        m.top.message = "Servidor não encontrado, tentando novamente..."
        Sleep(5000)
    end while
end sub

function isValidDiscoveryResponse(data as dynamic) as boolean
    if data = invalid or data.service <> "roku-media-server" or data.version <> 1
        return false
    end if
    if data.base_url = invalid or data.base_url = ""
        return false
    end if
    return Left(data.base_url, 7) = "http://"
end function
