package com.yuki.yukihub.siglus;

/**
 * Siglus 原生 messagebox 的协议常量与回退值。
 *
 * <p>Siglus 脚本通过 {@code SYSTEM.MESSAGEBOX_*} 弹原生对话框（存档覆盖确认、
 * 退出确认、错误提示等）。上游 Android 宿主把它桥接到 Java：引擎线程调
 * {@code SiglusActivity.onNativeMessagebox(handle, requestId, kind, title, message)}，
 * 宿主弹 {@code AlertDialog}，用户选择后把按钮值回传给引擎
 * （{@link NativeSiglus#submitMessageboxResult}）。
 *
 * <p><b>必须实现</b>：不接回调时引擎会一直等这个模态结果，表现为「点存档/退出没反应」。
 *
 * <p>{@code kind} 的取值与按钮值语义来自上游
 * {@code siglus_scene_vm::host::SiglusNativeMessageBoxKind}。
 */
public final class SiglusMessageBox {

    private SiglusMessageBox() { }

    /** 只有一个「确定」。 */
    public static final int KIND_OK = 0;
    /** 「确定 / 取消」。 */
    public static final int KIND_OK_CANCEL = 1;
    /** 「是 / 否」。 */
    public static final int KIND_YES_NO = 2;
    /** 「是 / 否 / 取消」。 */
    public static final int KIND_YES_NO_CANCEL = 3;

    /**
     * 宿主无法显示对话框时（Activity 已销毁、回调丢失等）必须提交的兜底值。
     *
     * <p>取值与上游 Android 宿主以及 siglus_rs 的按钮语义一致：OK=0、OK/Cancel 的 Cancel=1、
     * Yes/No 的 No=1、Yes/No/Cancel 的 Cancel=2。
     *
     * @param kind messagebox 类型
     * @return 兜底按钮值
     */
    public static long fallbackValue(int kind) {
        switch (kind) {
            case KIND_OK:
                return 0L;
            case KIND_OK_CANCEL:
                return 1L;
            case KIND_YES_NO:
                return 1L;
            case KIND_YES_NO_CANCEL:
                return 2L;
            default:
                return 0L;
        }
    }
}
