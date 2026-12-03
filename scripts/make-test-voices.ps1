# Genera audios de prueba con las voces sintéticas de Windows (16 kHz, mono) en data\tts.
# Sirven para comprobar que el modelo de voz distingue locutores; no sustituyen pruebas con personas.
Add-Type -AssemblyName System.Speech
$out = Join-Path $PSScriptRoot '..\data\tts'
New-Item -ItemType Directory -Force $out | Out-Null
$format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)
$phrases = @(
  'Confirmo, codigo cuatro siete uno nueve. Autorizo esta transferencia desde mi cuenta.',
  'Mi voz es mi firma y con ella autorizo los pagos de mi cuenta bancaria.',
  'Quiero enviar doscientos cincuenta pesos a Juan Perez el dia de hoy.',
  'Confirmo, codigo ocho dos cinco tres. Estoy de acuerdo con la operacion.'
)
$synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
foreach ($voice in $synth.GetInstalledVoices()) {
  $name = $voice.VoiceInfo.Name
  $tag = ($name -replace 'Microsoft ', '' -replace ' Desktop', '').ToLower()
  $synth.SelectVoice($name)
  for ($i = 0; $i -lt $phrases.Count; $i++) {
    $synth.SetOutputToWaveFile((Join-Path $out "$tag-$($i + 1).wav"), $format)
    $synth.Speak($phrases[$i])
  }
}
$synth.SetOutputToNull()

# Voces del motor nuevo de Windows (OneCore, p. ej. "Microsoft Raul" es-MX) que System.Speech no ve.
# Su salida ya es WAV PCM 16 kHz mono.
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null = [Windows.Media.SpeechSynthesis.SpeechSynthesizer, Windows.Media.SpeechSynthesis, ContentType = WindowsRuntime]
$null = [Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType = WindowsRuntime]
$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
  $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]
function Wait-WinRt($operation, [Type]$type) {
  $task = $asTask.MakeGenericMethod($type).Invoke($null, @($operation))
  $task.Wait(-1) | Out-Null
  $task.Result
}
$known = $synth.GetInstalledVoices() | ForEach-Object { $_.VoiceInfo.Name -replace 'Microsoft ', '' -replace ' Desktop', '' }
$winrt = New-Object Windows.Media.SpeechSynthesis.SpeechSynthesizer
foreach ($voice in [Windows.Media.SpeechSynthesis.SpeechSynthesizer]::AllVoices) {
  $tag = ($voice.DisplayName -replace 'Microsoft ', '')
  if ($known -contains $tag) { continue }  # ya generada arriba
  $winrt.Voice = $voice
  for ($i = 0; $i -lt $phrases.Count; $i++) {
    $stream = Wait-WinRt ($winrt.SynthesizeTextToStreamAsync($phrases[$i])) ([Windows.Media.SpeechSynthesis.SpeechSynthesisStream])
    $reader = New-Object Windows.Storage.Streams.DataReader($stream.GetInputStreamAt(0))
    $size = [uint32]$stream.Size
    $null = Wait-WinRt ($reader.LoadAsync($size)) ([uint32])
    $bytes = New-Object byte[] $size
    $reader.ReadBytes($bytes)
    [IO.File]::WriteAllBytes((Join-Path $out "$($tag.ToLower())-$($i + 1).wav"), $bytes)
  }
}
Get-ChildItem $out | Select-Object Name, Length
