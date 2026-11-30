using System;
using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using FloatClip.Desktop.Services;
using FloatClip.Desktop.ViewModels;
using FloatClip.Share;

namespace FloatClip.Desktop;

/** A modeless, stable view. Pairing and clipboard sessions remain owned by the host. */
public partial class ClipboardSharingView:UserControl,IDisposable
{
    readonly DevicePanelViewModel viewModel;
    public ClipboardSharingView(NativeClipboardSync sync):this(new ClipboardDeviceService(sync)){}
    internal ClipboardSharingView(IClipboardDeviceService service)
    {
        InitializeComponent();
        viewModel=new DevicePanelViewModel(service,action=>Dispatcher.BeginInvoke(action),(title,message)=>Dispatcher.Invoke(()=>MessageBox.Show(Window.GetWindow(this),message,title,MessageBoxButton.OKCancel,MessageBoxImage.Question)==MessageBoxResult.OK));
        DataContext=viewModel;
    }
    void PeerMenuClicked(object sender,RoutedEventArgs e)
    {
        if(sender is Button button&&button.ContextMenu is ContextMenu menu){menu.PlacementTarget=button;menu.IsOpen=true;}
    }
    void DirectEndpointClicked(object sender,RoutedEventArgs e)
    {
        if(sender is not MenuItem item||item.DataContext is not DevicePeerViewModel peer)return;
        var box=new TextBox{Text=viewModel.DirectEndpoint(peer)??"",MinWidth=360,Margin=new Thickness(0,10,0,10)};
        var message=new TextBlock{Text="只接受可达 IP，不使用 DNS。格式示例：p2p|10.7.0.8|24582\n也支持 tailscale / lan / manual。地址只负责路由，设备身份仍由现有授权密钥验证。",TextWrapping=TextWrapping.Wrap};
        var buttons=new StackPanel{Orientation=Orientation.Horizontal,HorizontalAlignment=HorizontalAlignment.Right};
        var clear=new Button{Content="清除",MinWidth=72,Margin=new Thickness(0,0,8,0)};var cancel=new Button{Content="取消",MinWidth=72,Margin=new Thickness(0,0,8,0)};var save=new Button{Content="保存",MinWidth=72};buttons.Children.Add(clear);buttons.Children.Add(cancel);buttons.Children.Add(save);
        var body=new StackPanel{Margin=new Thickness(18)};body.Children.Add(message);body.Children.Add(box);body.Children.Add(buttons);
        var dialog=new Window{Title="直连路径 · "+peer.Name,Content=body,SizeToContent=SizeToContent.WidthAndHeight,ResizeMode=ResizeMode.NoResize,WindowStartupLocation=WindowStartupLocation.CenterOwner,Owner=Window.GetWindow(this),ShowInTaskbar=false};
        cancel.Click+=(_,_)=>dialog.Close();clear.Click+=(_,_)=>{viewModel.SetDirectEndpoint(peer,null);dialog.Close();};
        save.Click+=(_,_)=>{try{_ = DirectEndpoint.Parse(box.Text.Trim());viewModel.SetDirectEndpoint(peer,box.Text.Trim());dialog.Close();}catch(Exception error){MessageBox.Show(dialog,error is System.IO.IOException?error.Message:"直连地址无效","直连路径",MessageBoxButton.OK,MessageBoxImage.Warning);}};
        dialog.ShowDialog();
    }

    void OpenBluetoothSettings(object sender,RoutedEventArgs e)
    {
        try{Process.Start(new ProcessStartInfo("ms-settings:bluetooth"){UseShellExecute=true});}
        catch{viewModel.ReportPlatformFailure("请从 Windows 设置中打开蓝牙和设备。");}
    }
    public void Dispose()=>viewModel.Dispose();
}
