import { contextBridge, ipcRenderer } from "electron";
contextBridge.exposeInMainWorld("callconnect",{openWhatsApp:(url:string)=>ipcRenderer.invoke("open-whatsapp",url)});
