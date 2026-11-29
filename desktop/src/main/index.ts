import { app, BrowserWindow, ipcMain, shell } from "electron";
import path from "node:path";
ipcMain.handle("open-whatsapp",async(_event,url:string)=>{const parsed=new URL(url);if(parsed.protocol!=="https:"||parsed.hostname!=="wa.me")throw new Error("Only the WhatsApp handoff link is allowed");await shell.openExternal(url)});
const createWindow=()=>{ const win=new BrowserWindow({width:1440,height:920,minWidth:1000,minHeight:680,backgroundColor:"#f7f8fa",webPreferences:{preload:path.join(__dirname,"preload.js"),contextIsolation:true,nodeIntegration:false,sandbox:true}}); if(process.env.VITE_DEV_SERVER_URL) win.loadURL(process.env.VITE_DEV_SERVER_URL); else win.loadFile(path.join(__dirname,"../dist/index.html")); };
app.whenReady().then(()=>{createWindow();app.on("activate",()=>{if(BrowserWindow.getAllWindows().length===0)createWindow()})});
app.on("window-all-closed",()=>{if(process.platform!=="darwin")app.quit()});
