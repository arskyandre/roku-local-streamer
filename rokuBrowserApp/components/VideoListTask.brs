sub init()
    m.top.functionName = "loadLibrary"
end sub

sub loadLibrary()
    baseUrl = m.top.serverUrl + "/api/library"

    transfer = CreateObject("roUrlTransfer")

    query = ""

    if m.top.path <> ""
        query = "path=" + transfer.Escape(m.top.path)
    end if

    if m.top.deviceId <> ""
        if query <> ""
            query = query + "&"
        end if
        query = query + "device_id=" + transfer.Escape(m.top.deviceId)
    end if

    url = baseUrl
    if query <> ""
        url = url + "?" + query
    end if

    transfer.SetUrl(url)

    response = transfer.GetToString()

    if response = ""
        m.top.error = true
        return
    end if

    data = ParseJson(response)

    if data = invalid
        m.top.error = true
        return
    end if

    m.top.items = data
    m.top.error = false
end sub
