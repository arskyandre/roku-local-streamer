sub init()
    m.background = m.top.FindNode("background")
    m.thumbnail = m.top.FindNode("thumbnail")
    m.placeholder = m.top.FindNode("placeholder")
    m.titleBackground = m.top.FindNode("titleBackground")
    m.titleAccent = m.top.FindNode("titleAccent")
    m.title = m.top.FindNode("title")
    m.focusBorder = m.top.FindNode("focusBorder")
    m.cardShadow = m.top.FindNode("cardShadow")
    m.progressScrim = m.top.FindNode("progressScrim")
    m.progressGroup = m.top.FindNode("progressGroup")
    m.progressStatus = m.top.FindNode("progressStatus")
    m.progressFill = m.top.FindNode("progressFill")

    m.zoomInAnimation = m.top.FindNode("zoomInAnimation")
    m.zoomOutAnimation = m.top.FindNode("zoomOutAnimation")
end sub


sub updateContent()
    if m.top.itemContent = invalid
        return
    end if

    m.title.text = m.top.itemContent.title

    if m.observedContent <> invalid
        m.observedContent.UnobserveField("progressPercent")
        m.observedContent.UnobserveField("progressCompleted")
    end if

    m.observedContent = m.top.itemContent
    m.observedContent.ObserveField("progressPercent", "updateProgress")
    m.observedContent.ObserveField("progressCompleted", "updateProgress")

    if m.top.itemContent.thumbnailUrl <> ""
        m.thumbnail.uri = m.top.itemContent.thumbnailUrl
        m.thumbnail.visible = true
        m.placeholder.visible = false
    else
        m.thumbnail.uri = ""
        m.thumbnail.visible = false
        m.placeholder.visible = true

        if m.top.itemContent.itemType = "folder"
            m.placeholder.text = "PASTA"
        else
            m.placeholder.text = "VÍDEO"
        end if
    end if

    updateProgress()
end sub

sub updateProgress()
    content = m.top.itemContent
    if content = invalid
        m.progressScrim.visible = false
        m.progressGroup.visible = false
        return
    end if

    if content.itemType = "folder"
        m.progressScrim.visible = true
        m.progressGroup.visible = true
        m.progressFill.width = 0
        if content.progressCompleted
            m.progressFill.width = 252
            m.progressFill.color = "0x56D6A7FF"
            m.progressStatus.text = "Concluído"
        else
            m.progressFill.color = "0xFF4F8BFF"
            m.progressStatus.text = "Não concluído"
        end if
        return
    else if content.itemType <> "video"
        m.progressScrim.visible = false
        m.progressGroup.visible = false
        return
    end if

    percent = content.progressPercent
    if percent < 0 then percent = 0
    if percent > 100 then percent = 100

    completed = content.progressCompleted
    if percent = 0 and not completed
        m.progressScrim.visible = false
        m.progressGroup.visible = false
        return
    end if

    m.progressScrim.visible = true
    m.progressGroup.visible = true
    m.progressFill.width = 252 * percent / 100

    if completed
        m.progressFill.color = "0x56D6A7FF"
        m.progressStatus.text = "Concluído"
    else
        m.progressFill.color = "0xFF4F8BFF"
        m.progressStatus.text = percent.ToStr() + "% visto"
    end if
end sub

sub updateFocus()
    if m.top.focusPercent > 0.5
        m.titleBackground.color = "0x242C40FF"
        m.titleAccent.color = "0xFF4F8BFF"
        m.title.color = "0xFFFFFFFF"
        m.focusBorder.opacity = 1.0
        m.cardShadow.opacity = 0.9

        m.zoomOutAnimation.control = "stop"
        m.zoomInAnimation.control = "start"
    else
        m.titleBackground.color = "0x151B2AFF"
        m.titleAccent.color = "0x3A4359FF"
        m.title.color = "0xDDE1EAFF"
        m.focusBorder.opacity = 0.0
        m.cardShadow.opacity = 0.55

        m.zoomInAnimation.control = "stop"
        m.zoomOutAnimation.control = "start"
    end if
end sub
