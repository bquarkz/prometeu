package p.studio.compiler.backend.irvm;

import java.util.Objects;

/** Manually maintained target contract. No runtime or CSV lookup occurs during compilation. */
public enum IRVMIntrinsicDefinition {
    VEC2_DOT("vec2.dot", 1, 0x1000, "vec2", "dot", 4, 1, "Float|Float|Float|Float", "Float", true, false, "ax|ay|bx|by", 10, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false|false|false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    VEC2_LENGTH("vec2.length", 1, 0x1001, "vec2", "length", 2, 1, "Float|Float", "Float", true, false, "x|y", 40, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_FROM_RAW("color.from_raw", 1, 0x1100, "color", "from_raw", 1, 1, "Int64", "builtin:color", true, false, "raw", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_RGB("color.rgb", 1, 0x1101, "color", "rgb", 3, 1, "Int64|Int64|Int64", "builtin:color", true, false, "r|g|b", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false|false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_RGBA("color.rgba", 1, 0x1102, "color", "rgba", 4, 1, "Int64|Int64|Int64|Int64", "builtin:color", true, false, "r|g|b|a", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false|false|false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_HTML_RGBA("color.html_rgba", 1, 0x1103, "color", "html_rgba", 1, 1, "String", "builtin:color", true, false, "value", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_GRAY_SCALE("color.gray_scale", 1, 0x1104, "color", "gray_scale", 1, 1, "Int64", "builtin:color", true, false, "value", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_HEX("color.hex", 1, 0x1105, "color", "hex", 1, 1, "builtin:color", "Int64", true, false, "color", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_ALPHA("color.alpha", 1, 0x1106, "color", "alpha", 1, 1, "builtin:color", "Int64", true, false, "color", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_BLACK("color.black", 1, 0x1120, "color", "black", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_WHITE("color.white", 1, 0x1121, "color", "white", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_RED("color.red", 1, 0x1122, "color", "red", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_GREEN("color.green", 1, 0x1123, "color", "green", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_BLUE("color.blue", 1, 0x1124, "color", "blue", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_YELLOW("color.yellow", 1, 0x1125, "color", "yellow", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_ORANGE("color.orange", 1, 0x1126, "color", "orange", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_INDIGO("color.indigo", 1, 0x1127, "color", "indigo", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_GRAY("color.gray", 1, 0x1128, "color", "gray", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_CYAN("color.cyan", 1, 0x1129, "color", "cyan", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_MAGENTA("color.magenta", 1, 0x112A, "color", "magenta", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    COLOR_TRANSPARENT("color.transparent", 1, 0x112B, "color", "transparent", 0, 1, "", "builtin:color", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_UP_PRESSED("input.pad.up.pressed", 1, 0x2100, "input.pad.up", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_UP_RELEASED("input.pad.up.released", 1, 0x2101, "input.pad.up", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_UP_DOWN("input.pad.up.down", 1, 0x2102, "input.pad.up", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_UP_HOLD("input.pad.up.hold", 1, 0x2103, "input.pad.up", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_DOWN_PRESSED("input.pad.down.pressed", 1, 0x2104, "input.pad.down", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_DOWN_RELEASED("input.pad.down.released", 1, 0x2105, "input.pad.down", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_DOWN_DOWN("input.pad.down.down", 1, 0x2106, "input.pad.down", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_DOWN_HOLD("input.pad.down.hold", 1, 0x2107, "input.pad.down", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_LEFT_PRESSED("input.pad.left.pressed", 1, 0x2108, "input.pad.left", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_LEFT_RELEASED("input.pad.left.released", 1, 0x2109, "input.pad.left", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_LEFT_DOWN("input.pad.left.down", 1, 0x210A, "input.pad.left", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_LEFT_HOLD("input.pad.left.hold", 1, 0x210B, "input.pad.left", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_RIGHT_PRESSED("input.pad.right.pressed", 1, 0x210C, "input.pad.right", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_RIGHT_RELEASED("input.pad.right.released", 1, 0x210D, "input.pad.right", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_RIGHT_DOWN("input.pad.right.down", 1, 0x210E, "input.pad.right", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_RIGHT_HOLD("input.pad.right.hold", 1, 0x210F, "input.pad.right", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_A_PRESSED("input.pad.a.pressed", 1, 0x2110, "input.pad.a", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_A_RELEASED("input.pad.a.released", 1, 0x2111, "input.pad.a", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_A_DOWN("input.pad.a.down", 1, 0x2112, "input.pad.a", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_A_HOLD("input.pad.a.hold", 1, 0x2113, "input.pad.a", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_B_PRESSED("input.pad.b.pressed", 1, 0x2114, "input.pad.b", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_B_RELEASED("input.pad.b.released", 1, 0x2115, "input.pad.b", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_B_DOWN("input.pad.b.down", 1, 0x2116, "input.pad.b", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_B_HOLD("input.pad.b.hold", 1, 0x2117, "input.pad.b", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_X_PRESSED("input.pad.x.pressed", 1, 0x2118, "input.pad.x", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_X_RELEASED("input.pad.x.released", 1, 0x2119, "input.pad.x", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_X_DOWN("input.pad.x.down", 1, 0x211A, "input.pad.x", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_X_HOLD("input.pad.x.hold", 1, 0x211B, "input.pad.x", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_Y_PRESSED("input.pad.y.pressed", 1, 0x211C, "input.pad.y", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_Y_RELEASED("input.pad.y.released", 1, 0x211D, "input.pad.y", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_Y_DOWN("input.pad.y.down", 1, 0x211E, "input.pad.y", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_Y_HOLD("input.pad.y.hold", 1, 0x211F, "input.pad.y", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_L_PRESSED("input.pad.l.pressed", 1, 0x2120, "input.pad.l", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_L_RELEASED("input.pad.l.released", 1, 0x2121, "input.pad.l", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_L_DOWN("input.pad.l.down", 1, 0x2122, "input.pad.l", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_L_HOLD("input.pad.l.hold", 1, 0x2123, "input.pad.l", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_R_PRESSED("input.pad.r.pressed", 1, 0x2124, "input.pad.r", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_R_RELEASED("input.pad.r.released", 1, 0x2125, "input.pad.r", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_R_DOWN("input.pad.r.down", 1, 0x2126, "input.pad.r", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_R_HOLD("input.pad.r.hold", 1, 0x2127, "input.pad.r", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_START_PRESSED("input.pad.start.pressed", 1, 0x2128, "input.pad.start", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_START_RELEASED("input.pad.start.released", 1, 0x2129, "input.pad.start", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_START_DOWN("input.pad.start.down", 1, 0x212A, "input.pad.start", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_START_HOLD("input.pad.start.hold", 1, 0x212B, "input.pad.start", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_SELECT_PRESSED("input.pad.select.pressed", 1, 0x212C, "input.pad.select", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_SELECT_RELEASED("input.pad.select.released", 1, 0x212D, "input.pad.select", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_SELECT_DOWN("input.pad.select.down", 1, 0x212E, "input.pad.select", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_PAD_SELECT_HOLD("input.pad.select.hold", 1, 0x212F, "input.pad.select", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_TOUCH_BUTTON_PRESSED("input.touch.button.pressed", 1, 0x2130, "input.touch.button", "pressed", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_TOUCH_BUTTON_RELEASED("input.touch.button.released", 1, 0x2131, "input.touch.button", "released", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_TOUCH_BUTTON_DOWN("input.touch.button.down", 1, 0x2132, "input.touch.button", "down", 0, 1, "", "Bool", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_TOUCH_BUTTON_HOLD("input.touch.button.hold", 1, 0x2133, "input.touch.button", "hold", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_TOUCH_X("input.touch.x", 1, 0x2134, "input.touch", "x", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    INPUT_TOUCH_Y("input.touch.y", 1, 0x2135, "input.touch", "y", 0, 1, "", "Int64", true, false, "", 1, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "", "host_buffered_v1", "existing_contract_v1", "host", null, 0)),
    MATH_I32_MIN("math.i32.min", 1, 0x3000, "math.i32", "min", 2, 1, "Int32|Int32", "Int32", true, false, "a|b", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I32_MAX("math.i32.max", 1, 0x3001, "math.i32", "max", 2, 1, "Int32|Int32", "Int32", true, false, "a|b", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I32_CLAMP("math.i32.clamp", 1, 0x3002, "math.i32", "clamp", 3, 1, "Int32|Int32|Int32", "Int32", true, false, "value|min|max", 4, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I32_ABS("math.i32.abs", 1, 0x3003, "math.i32", "abs", 1, 1, "Int32", "Int32", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I64_MIN("math.i64.min", 1, 0x3004, "math.i64", "min", 2, 1, "Int64|Int64", "Int64", true, false, "a|b", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I64_MAX("math.i64.max", 1, 0x3005, "math.i64", "max", 2, 1, "Int64|Int64", "Int64", true, false, "a|b", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I64_CLAMP("math.i64.clamp", 1, 0x3006, "math.i64", "clamp", 3, 1, "Int64|Int64|Int64", "Int64", true, false, "value|min|max", 4, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I64_ABS("math.i64.abs", 1, 0x3007, "math.i64", "abs", 1, 1, "Int64", "Int64", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_MIN("mathf.min", 1, 0x3008, "mathf", "min", 2, 1, "Float|Float", "Float", true, false, "a|b", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_MAX("mathf.max", 1, 0x3009, "mathf", "max", 2, 1, "Float|Float", "Float", true, false, "a|b", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_CLAMP("mathf.clamp", 1, 0x300A, "mathf", "clamp", 3, 1, "Float|Float|Float", "Float", true, false, "value|min|max", 4, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_ABS("mathf.abs", 1, 0x300B, "mathf", "abs", 1, 1, "Float", "Float", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_FLOOR("mathf.floor", 1, 0x300C, "mathf", "floor", 1, 1, "Float", "Float", true, false, "value", 4, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_CEIL("mathf.ceil", 1, 0x300D, "mathf", "ceil", 1, 1, "Float", "Float", true, false, "value", 4, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_TRUNC("mathf.trunc", 1, 0x300E, "mathf", "trunc", 1, 1, "Float", "Float", true, false, "value", 4, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_ROUND("mathf.round", 1, 0x300F, "mathf", "round", 1, 1, "Float", "Float", true, false, "value", 4, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_SQRT("mathf.sqrt", 1, 0x3010, "mathf", "sqrt", 1, 1, "Float", "Float", true, false, "value", 16, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_SIN("mathf.sin", 1, 0x3011, "mathf", "sin", 1, 1, "Float", "Float", true, false, "angle", 32, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_COS("mathf.cos", 1, 0x3012, "mathf", "cos", 1, 1, "Float", "Float", true, false, "angle", 32, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_ATAN2("mathf.atan2", 1, 0x3013, "mathf", "atan2", 2, 1, "Float|Float", "Float", true, false, "y|x", 48, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false|false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I32_TO_I64("math.i32.to_i64", 1, 0x3014, "math.i32", "to_i64", 1, 1, "Int32", "Int64", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I64_TO_I32("math.i64.to_i32", 1, 0x3015, "math.i64", "to_i32", 1, 1, "Int64", "Int32", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I32_TO_FLOAT("math.i32.to_float", 1, 0x3016, "math.i32", "to_float", 1, 1, "Int32", "Float", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATH_I64_TO_FLOAT("math.i64.to_float", 1, 0x3017, "math.i64", "to_float", 1, 1, "Int64", "Float", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_TO_I32("mathf.to_i32", 1, 0x3018, "mathf", "to_i32", 1, 1, "Float", "Int32", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    MATHF_TO_I64("mathf.to_i64", 1, 0x3019, "mathf", "to_i64", 1, 1, "Float", "Int64", true, false, "value", 2, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    RANDOM_NEW("random.new", 1, 0x4000, "random", "new", 1, 1, "Int64", "builtin:Random", true, true, "seed", 32, true, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "vm_owned_v1", "existing_contract_v1", "vm_state", null, 0)),
    RANDOM_NEXT("random.next", 1, 0x4001, "random", "next", 1, 1, "builtin:Random", "Int64", true, false, "rng", 8, true, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "true", "vm_owned_v1", "existing_contract_v1", "vm_state", null, 0)),
    RANDOM_NEXTF("random.nextf", 1, 0x4002, "random", "nextf", 1, 1, "builtin:Random", "Float", true, false, "rng", 12, true, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "true", "vm_owned_v1", "existing_contract_v1", "vm_state", null, 0)),
    RANDOM_RANGE("random.range", 1, 0x4003, "random", "range", 3, 1, "builtin:Random|Int64|Int64", "Int64", true, false, "rng|min|max", 4, true, CostModel.RANDOM_REJECTION_V1, 8, 64, new IRVMIntrinsicProfile(2, "true|false|false", "vm_owned_v1", "existing_contract_v1", "vm_state", null, 0)),

    HASH_I64("hash.i64", 1, 0x4100, "hash", "i64", 1, 1, "Int64", "Int64", true, false, "value", 8, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    HASH_FLOAT("hash.float", 1, 0x4101, "hash", "float", 1, 1, "Float", "Int64", true, false, "value", 8, false, CostModel.FIXED, 0, 0, new IRVMIntrinsicProfile(2, "false", "borrowed_inline_v1", "none", "none", null, 0)),
    HASH_STRING("hash.string", 1, 0x4102, "hash", "string", 1, 1, "String", "Int64", true, false, "value", 8, false, CostModel.ARGUMENT_UTF8_BYTES_V1, 0, 0, new IRVMIntrinsicProfile(2, "true", "borrowed_inline_v1", "none", "none", 0, 1));

    private final IRVMIntrinsicProfile profile;
    private final String canonicalName;
    private final long canonicalVersion;
    private final int finalId;
    private final String owner;
    private final String name;
    private final int argSlots;
    private final int retSlots;
    private final String argLayout;
    private final String retLayout;
    private final boolean deterministic;
    private final boolean mayAllocate;
    private final String parameterNames;
    private final long costCycles;
    private final boolean mutatesGuestState;
    private final CostModel costModel;
    private final long attemptCostCycles;
    private final int maxAttempts;
    private final java.util.List<Carrier> argumentCarriers;
    private final java.util.List<Carrier> resultCarriers;

    IRVMIntrinsicDefinition(
            final String canonicalName,
            final long canonicalVersion,
            final int finalId,
            final String owner,
            final String name,
            final int argSlots,
            final int retSlots,
            final String argLayout,
            final String retLayout,
            final boolean deterministic,
            final boolean mayAllocate,
            final String parameterNames,
            final long costCycles,
            final boolean mutatesGuestState,
            final CostModel costModel,
            final long attemptCostCycles,
            final int maxAttempts,
            final IRVMIntrinsicProfile profile) {
        this.canonicalName = requireNonBlank(canonicalName, "canonicalName");
        this.canonicalVersion = requireNonNegative(canonicalVersion, "canonicalVersion");
        this.finalId = finalId;
        this.owner = requireNonBlank(owner, "owner");
        this.name = requireNonBlank(name, "name");
        this.argSlots = requireNonNegative(argSlots, "argSlots");
        this.retSlots = requireNonNegative(retSlots, "retSlots");
        this.argLayout = Objects.requireNonNull(argLayout, "argLayout");
        this.retLayout = Objects.requireNonNull(retLayout, "retLayout");
        this.deterministic = deterministic;
        this.mayAllocate = mayAllocate;
        this.parameterNames = Objects.requireNonNull(parameterNames, "parameterNames");
        this.costCycles = requireNonNegative(costCycles, "costCycles");
        this.mutatesGuestState = mutatesGuestState;
        this.costModel = Objects.requireNonNull(costModel, "costModel");
        this.attemptCostCycles = requireNonNegative(attemptCostCycles, "attemptCostCycles");
        this.maxAttempts = requireNonNegative(maxAttempts, "maxAttempts");
        this.argumentCarriers = parseLayout(argLayout);
        this.resultCarriers = parseLayout(retLayout);
        if (!canonicalName.equals(owner + "." + name)
                || argumentCarriers.size() != argSlots || resultCarriers.size() != retSlots
                || (parameterNames.isEmpty() ? 0 : parameterNames.split("\\|", -1).length) != argSlots) {
            throw new IllegalArgumentException("incoherent intrinsic definition: " + canonicalName);
        }
        this.profile = Objects.requireNonNull(profile, "profile");
        profile.validate(argumentCarriers, costModel, deterministic, mayAllocate, mutatesGuestState,
                costCycles, attemptCostCycles, maxAttempts);
    }

    public IRVMIntrinsicProfile profile() { return profile; }
    public java.util.List<Boolean> nullableArguments() { return profile.nullableArguments(); }

    public String canonicalName() {
        return canonicalName;
    }

    public long canonicalVersion() {
        return canonicalVersion;
    }

    public int finalId() {
        return finalId;
    }

    public String owner() {
        return owner;
    }

    public String intrinsicName() {
        return name;
    }

    public int argSlots() {
        return argSlots;
    }

    public int retSlots() {
        return retSlots;
    }

    public String argLayout() {
        return argLayout;
    }

    public String retLayout() {
        return retLayout;
    }

    public boolean deterministic() {
        return deterministic;
    }

    public boolean mayAllocate() {
        return mayAllocate;
    }

    public String canonicalIdentity() {
        return canonicalName + "@" + canonicalVersion;
    }

    public String parameterNames() { return parameterNames; }
    public long costCycles() { return costCycles; }
    public boolean mutatesGuestState() { return mutatesGuestState; }
    public CostModel costModel() { return costModel; }
    public long attemptCostCycles() { return attemptCostCycles; }
    public int maxAttempts() { return maxAttempts; }
    public java.util.List<Carrier> argumentCarriers() { return argumentCarriers; }
    public java.util.List<Carrier> resultCarriers() { return resultCarriers; }

    public void validateSignature(Integer arguments, Integer results) {
        if (arguments == null || results == null || arguments != argSlots || results != retSlots) {
            throw new IllegalArgumentException("intrinsic ABI mismatch for " + canonicalIdentity()
                    + ": provider=" + argSlots + "->" + retSlots + ", caller=" + arguments + "->" + results);
        }
    }

    static java.util.List<Carrier> parseLayout(String layout) {
        return layout.isEmpty() ? java.util.List.of()
                : java.util.Arrays.stream(layout.split("\\|", -1)).map(Carrier::fromToken).toList();
    }

    public enum CostModel {
        FIXED("fixed"), RANDOM_REJECTION_V1("random_rejection_v1"), ARGUMENT_UTF8_BYTES_V1("argument_utf8_bytes_v1");
        private final String token;
        CostModel(String token) { this.token = token; }
        public String token() { return token; }
        public static CostModel fromToken(String token) {
            for (var model : values()) if (model.token.equals(token)) return model;
            throw new IllegalArgumentException("unsupported intrinsic cost model: " + token);
        }
    }

    /** Explicit runtime ABI atoms, not source-language type aliases. */
    public enum Carrier {
        INT32("Int32"), INT64("Int64"), FLOAT("Float"), BOOL("Bool"), STRING("String"),
        COLOR("builtin:color"), RANDOM("builtin:Random");
        private final String token;
        Carrier(String token) { this.token = token; }
        public String token() { return token; }
        public static Carrier fromToken(String token) {
            for (var value : values()) if (value.token.equals(token)) return value;
            throw new IllegalArgumentException("unsupported runtime ABI carrier: " + token);
        }
    }

    private static String requireNonBlank(
            final String value,
            final String fieldName) {
        final var normalized = Objects.requireNonNull(value, fieldName);
        if (normalized.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return normalized;
    }

    private static int requireNonNegative(
            final int value,
            final String fieldName) {
        if (value < 0) {
            throw new IllegalArgumentException(fieldName + " must be non-negative");
        }
        return value;
    }

    private static long requireNonNegative(
            final long value,
            final String fieldName) {
        if (value < 0) {
            throw new IllegalArgumentException(fieldName + " must be non-negative");
        }
        return value;
    }
}
