package to.pubky.maps.search

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.CAMPING_FILLED_GLYPH
import to.pubky.maps.ui.CAMPING_GLYPH
import to.pubky.maps.ui.LOCAL_PARKING_GLYPH
import to.pubky.maps.ui.RV_HOOKUP_GLYPH

/**
 * The glyph of each kind of place for rows and the search page's tiles: Material Symbols Rounded
 * (weight 400, optical size 24, unfilled; Apache-2.0, from google/material-design-icons), as the
 * app's other icons ([AppIcons]). Its comment names the symbol.
 */
private val KIND_GLYPHS: Map<PlaceKind, String> =
    mapOf(
        // restaurant
        PlaceKind.Food to
            "M280-600v-240q0-17 11.5-28.5T320-880q17 0 28.5 11.5T360-840v240h40v-240q0-17 11.5-28.5T440-880" +
            "q17 0 28.5 11.5T480-840v240q0 56-34.5 98T360-446v326q0 17-11.5 28.5T320-80q-17 0-28.5-11.5T280-120v-326" +
            "q-51-14-85.5-56T160-600v-240q0-17 11.5-28.5T200-880q17 0 28.5 11.5T240-840v240h40Zm400 200h-80" +
            "q-17 0-28.5-11.5T560-440v-240q0-70 51.5-135T718-880q18 0 30 14t12 33v713q0 17-11.5 28.5T720-80" +
            "q-17 0-28.5-11.5T680-120v-280Z",
        // local_cafe
        PlaceKind.Cafe to
            "M200-120q-17 0-28.5-11.5T160-160q0-17 11.5-28.5T200-200h560q17 0 28.5 11.5T800-160q0 17-11.5 28.5" +
            "T760-120H200Zm120-160q-66 0-113-47t-47-113v-320q0-33 23.5-56.5T240-840h560q33 0 56.5 23.5T880-760v120" +
            "q0 33-23.5 56.5T800-560h-80v120q0 66-47 113t-113 47H320Zm0-80h240q33 0 56.5-23.5T640-440v-320H240v320" +
            "q0 33 23.5 56.5T320-360Zm400-280h80v-120h-80v120ZM320-360h-80 400-320Z",
        // local_bar
        PlaceKind.Bar to
            "M440-200v-200L138-740q-8-8-13-18.5t-5-21.5q0-26 18-43t44-17h596q26 0 44 17t18 43q0 11-5 21.5T822-740" +
            "L520-400v200h160q17 0 28.5 11.5T720-160q0 17-11.5 28.5T680-120H280q-17 0-28.5-11.5T240-160" +
            "q0-17 11.5-28.5T280-200h160ZM298-680h364l72-80H226l72 80Zm182 204 111-124H369l111 124Zm0 0Z",
        // bakery_dining
        PlaceKind.Bakery to
            "M804-282q17 9 30-4t4-30l-58-108-42 108 66 34Zm-200-38h48l96-238q3-8-1.5-13.5T736-580l-80-32" +
            "q-9-3-17.5 2T628-596l-24 276Zm-296 0h48l-24-276q-2-11-10.5-15t-17.5-1l-80 32q-8 3-11.5 8.5T212-558" +
            "l96 238Zm-152 38 66-34-42-108-58 108q-9 17 4 30t30 4Zm280-38h88l30-338q2-9-4.5-15.5T534-680H426" +
            "q-8 0-14.5 6.5T406-658l30 338ZM138-200q-42 0-70-31.5T40-306q0-12 3.5-23.5T52-352l88-168q-14-40 1-79" +
            "t53-55l80-32q14-5 28-7t28 1q14-29 39-48.5t57-19.5h108q32 0 57 19.5t39 48.5q14-2 28-.5t28 6.5l80 32" +
            "q40 16 56 55t-2 77l88 168q6 11 9 23t3 25q0 45-30.5 75.5T814-200q-11 0-22-2.5t-22-7.5l-62-30H250l-56 30" +
            "q-13 7-27.5 8.5T138-200Zm342-280Z",
        // shopping_cart
        PlaceKind.Supermarket to
            "M280-80q-33 0-56.5-23.5T200-160q0-33 23.5-56.5T280-240q33 0 56.5 23.5T360-160q0 33-23.5 56.5T280-80Z" +
            "m400 0q-33 0-56.5-23.5T600-160q0-33 23.5-56.5T680-240q33 0 56.5 23.5T760-160q0 33-23.5 56.5T680-80Z" +
            "M246-720l96 200h280l110-200H246Zm-38-80h590q23 0 35 20.5t1 41.5L692-482q-11 20-29.5 31T622-440H324" +
            "l-44 80h440q17 0 28.5 11.5T760-320q0 17-11.5 28.5T720-280H280q-45 0-68-39.5t-2-78.5l54-98-144-304H80" +
            "q-17 0-28.5-11.5T40-840q0-17 11.5-28.5T80-880h65q11 0 21 6t15 17l27 57Zm134 280h280-280Z",
        // hotel
        PlaceKind.Hotel to
            "M80-200q-17 0-28.5-11.5T40-240v-520q0-17 11.5-28.5T80-800q17 0 28.5 11.5T120-760v360h320v-240" +
            "q0-33 23.5-56.5T520-720h240q66 0 113 47t47 113v320q0 17-11.5 28.5T880-200q-17 0-28.5-11.5T840-240v-80" +
            "H120v80q0 17-11.5 28.5T80-200Zm200-240q-50 0-85-35t-35-85q0-50 35-85t85-35q50 0 85 35t35 85q0 50-35 85" +
            "t-85 35Zm240 40h320v-160q0-33-23.5-56.5T760-640H520v240ZM280-520q17 0 28.5-11.5T320-560q0-17-11.5-28.5" +
            "T280-600q-17 0-28.5 11.5T240-560q0 17 11.5 28.5T280-520Zm0-40Zm240-80v240-240Z",
        // local_pharmacy
        PlaceKind.Pharmacy to
            "M204-120q-42 0-65.5-33T128-225l72-215-72-215q-13-39 10.5-72t65.5-33h424l41-113q7-20 25.5-28.5" +
            "T733-903q20 7 28.5 25.5T763-839l-29 79h22q42 0 65.5 33t10.5 72l-72 215 72 215q13 39-10.5 72T756-120H204Z" +
            "m236-160h80v-120h120v-80H520v-120h-80v120H320v80h120v120Zm-236 80h552l-80-240 80-240H204l80 240-80 240Z" +
            "m276-240Z",
        // local_gas_station
        PlaceKind.Fuel to
            "M160-160v-600q0-33 23.5-56.5T240-840h240q33 0 56.5 23.5T560-760v280h40q33 0 56.5 23.5T680-400v180" +
            "q0 17 11.5 28.5T720-180q17 0 28.5-11.5T760-220v-288q-9 5-19 6.5t-21 1.5q-42 0-71-29t-29-71" +
            "q0-32 17.5-57.5T684-694l-63-63q-9-9-9-21t9-21q8-8 20.5-8.5T663-800l127 124q15 15 22.5 35t7.5 41v380" +
            "q0 42-29 71t-71 29q-42 0-71-29t-29-71v-200h-60v260q0 17-11.5 28.5T520-120H200q-17 0-28.5-11.5T160-160Z" +
            "m80-400h240v-200H240v200Zm480 0q17 0 28.5-11.5T760-600q0-17-11.5-28.5T720-640q-17 0-28.5 11.5T680-600" +
            "q0 17 11.5 28.5T720-560ZM240-200h240v-280H240v280Zm240 0H240h240Z",
        // rv_hookup
        PlaceKind.CaravanSite to RV_HOOKUP_GLYPH,
        // camping
        PlaceKind.CampSite to CAMPING_GLYPH,
        // local_parking
        PlaceKind.Parking to LOCAL_PARKING_GLYPH,
        // train
        PlaceKind.Transit to
            "M160-340v-380q0-53 27.5-84.5t72.5-48q45-16.5 102.5-22T480-880q66 0 124.5 5.5t102 22" +
            "q43.5 16.5 68.5 48t25 84.5v380q0 59-40.5 99.5T660-200l20 20q17 17 8 38.5T655-120q-7 0-13.5-2.5T630-130" +
            "l-70-70H400l-70 70q-5 5-11.5 7.5T305-120q-23 0-32.5-21.5T280-180l20-20q-59 0-99.5-40.5T160-340Zm320-460" +
            "q-106 0-155 12.5T258-760h448q-15-17-64.5-28.5T480-800ZM240-560h200v-120H240v120Zm420 80H240h480-60Z" +
            "m-140-80h200v-120H520v120ZM340-320q26 0 43-17t17-43q0-26-17-43t-43-17q-26 0-43 17t-17 43q0 26 17 43" +
            "t43 17Zm280 0q26 0 43-17t17-43q0-26-17-43t-43-17q-26 0-43 17t-17 43q0 26 17 43t43 17Zm-320 40h360" +
            "q26 0 43-17t17-43v-140H240v140q0 26 17 43t43 17Zm180-480h226-448 222Z",
        // account_balance
        PlaceKind.Culture to
            "M200-320v-200q0-17 11.5-28.5T240-560q17 0 28.5 11.5T280-520v200q0 17-11.5 28.5T240-280" +
            "q-17 0-28.5-11.5T200-320Zm240 0v-200q0-17 11.5-28.5T480-560q17 0 28.5 11.5T520-520v200q0 17-11.5 28.5" +
            "T480-280q-17 0-28.5-11.5T440-320ZM120-120q-17 0-28.5-11.5T80-160q0-17 11.5-28.5T120-200h720" +
            "q17 0 28.5 11.5T880-160q0 17-11.5 28.5T840-120H120Zm560-200v-200q0-17 11.5-28.5T720-560q17 0 28.5 11.5" +
            "T760-520v200q0 17-11.5 28.5T720-280q-17 0-28.5-11.5T680-320Zm160-320H116q-15 0-25.5-10.5T80-676v-22" +
            "q0-11 5.5-19t14.5-13l344-172q17-8 36-8t36 8l342 171q11 5 16.5 15t5.5 21v15q0 17-11.5 28.5T840-640Z" +
            "m-582-80h444-444Zm0 0h444L480-830 258-720Z",
        // school
        PlaceKind.Education to
            "M242-249q-20-11-31-29.5T200-320v-192l-96-53q-11-6-16-15t-5-20q0-11 5-20t16-15l338-184q9-5 18.5-7.5" +
            "T480-829q10 0 19.5 2.5T518-819l381 208q10 5 15.5 14.5T920-576v256q0 17-11.5 28.5T880-280q-17 0-28.5-11.5" +
            "T840-320v-236l-80 44v192q0 23-11 41.5T718-249L518-141q-9 5-18.5 7.5T480-131q-10 0-19.5-2.5T442-141" +
            "L242-249Zm238-203 274-148-274-148-274 148 274 148Zm0 241 200-108v-151l-161 89q-9 5-19 7.5t-20 2.5" +
            "q-10 0-20-2.5t-19-7.5l-161-89v151l200 108Zm0-241Zm0 121Zm0 0Z",
        // shopping_bag
        PlaceKind.Shop to
            "M240-80q-33 0-56.5-23.5T160-160v-480q0-33 23.5-56.5T240-720h80q0-66 47-113t113-47q66 0 113 47t47 113" +
            "h80q33 0 56.5 23.5T800-640v480q0 33-23.5 56.5T720-80H240Zm0-80h480v-480h-80v80q0 17-11.5 28.5T600-520" +
            "q-17 0-28.5-11.5T560-560v-80H400v80q0 17-11.5 28.5T360-520q-17 0-28.5-11.5T320-560v-80h-80v480Zm160-560" +
            "h160q0-33-23.5-56.5T480-800q-33 0-56.5 23.5T400-720ZM240-160v-480 480Z",
        // landscape
        PlaceKind.Nature to
            "M120-240q-25 0-36-22t4-42l160-213q6-8 14.5-12t17.5-4q9 0 17.5 4t14.5 12l148 197h300L560-586l-68 90" +
            "q-12 16-28 16.5t-28-8.5q-12-9-16-24.5t8-31.5l100-133q6-8 14.5-12t17.5-4q9 0 17.5 4t14.5 12l280 373" +
            "q15 20 4 42t-36 22H120Zm340-80h300-312 68.5H460Zm-260 0h160l-80-107-80 107Zm0 0h160-160Z",
        // location_city
        PlaceKind.Area to
            "M120-200v-400q0-33 23.5-56.5T200-680h160v-47q0-16 6-30.5t17-25.5l40-40q23-23 57-23t57 23l40 40" +
            "q11 11 17 25.5t6 30.5v207h160q33 0 56.5 23.5T840-440v240q0 33-23.5 56.5T760-120H200q-33 0-56.5-23.5" +
            "T120-200Zm80 0h80v-80h-80v80Zm0-160h80v-80h-80v80Zm0-160h80v-80h-80v80Zm240 320h80v-80h-80v80Zm0-160h80" +
            "v-80h-80v80Zm0-160h80v-80h-80v80Zm0-160h80v-80h-80v80Zm240 480h80v-80h-80v80Zm0-160h80v-80h-80v80Z",
        // signpost
        PlaceKind.Street to
            "M440-120v-120H273q-16 0-30.5-6T217-263l-69-69q-12-12-12-28t12-28l69-69q11-11 25.5-17t30.5-6h167v-80" +
            "H200q-17 0-28.5-11.5T160-600v-160q0-17 11.5-28.5T200-800h240v-40q0-17 11.5-28.5T480-880q17 0 28.5 11.5" +
            "T520-840v40h167q16 0 30.5 6t25.5 17l69 69q12 12 12 28t-12 28l-69 69q-11 11-25.5 17t-30.5 6H520v80h240" +
            "q17 0 28.5 11.5T800-440v160q0 17-11.5 28.5T760-240H520v120q0 17-11.5 28.5T480-80q-17 0-28.5-11.5T440-120" +
            "ZM240-640h447l40-40-40-40H240v80Zm33 320h447v-80H273l-40 40 40 40Zm-33-320v-80 80Zm480 320v-80 80Z",
        // my_location
        PlaceKind.Point to
            "M440-82v-40q-125-14-214.5-103.5T122-440H82q-17 0-28.5-11.5T42-480q0-17 11.5-28.5T82-520h40" +
            "q14-125 103.5-214.5T440-838v-40q0-17 11.5-28.5T480-918q17 0 28.5 11.5T520-878v40q125 14 214.5 103.5" +
            "T838-520h40q17 0 28.5 11.5T918-480q0 17-11.5 28.5T878-440h-40q-14 125-103.5 214.5T520-122v40" +
            "q0 17-11.5 28.5T480-42q-17 0-28.5-11.5T440-82Zm40-118q116 0 198-82t82-198q0-116-82-198t-198-82" +
            "q-116 0-198 82t-82 198q0 116 82 198t198 82Zm0-120q-66 0-113-47t-47-113q0-66 47-113t113-47q66 0 113 47" +
            "t47 113q0 66-47 113t-113 47Zm0-80q33 0 56.5-23.5T560-480q0-33-23.5-56.5T480-560q-33 0-56.5 23.5T400-480" +
            "q0 33 23.5 56.5T480-400Zm0-80Z",
        // event
        PlaceKind.Event to
            "M580-240q-42 0-71-29t-29-71q0-42 29-71t71-29q42 0 71 29t29 71q0 42-29 71t-71 29ZM200-80q-33 0-56.5-23.5T120-160v-560" +
            "q0-33 23.5-56.5T200-800h40v-40q0-17 11.5-28.5T280-880q17 0 28.5 11.5T320-840v40h320v-40q0-17 11.5-28.5" +
            "T680-880q17 0 28.5 11.5T720-840v40h40q33 0 56.5 23.5T840-720v560q0 33-23.5 56.5T760-80H200Zm0-80h560v-400" +
            "H200v400Zm0-480h560v-80H200v80Zm0 0v-80 80Z",
    )

/**
 * The same symbols filled, for the map's pins and badges: a white glyph of 12 dp on a pin reads as a
 * shape only when it is solid.
 */
private val KIND_GLYPHS_FILLED: Map<PlaceKind, String> =
    mapOf(
        // restaurant
        PlaceKind.Food to
            "M280-600v-240q0-17 11.5-28.5T320-880q17 0 28.5 11.5T360-840v240h40v-240q0-17 11.5-28.5T440-880" +
            "q17 0 28.5 11.5T480-840v240q0 56-34.5 98T360-446v326q0 17-11.5 28.5T320-80q-17 0-28.5-11.5T280-120v-326" +
            "q-51-14-85.5-56T160-600v-240q0-17 11.5-28.5T200-880q17 0 28.5 11.5T240-840v240h40Zm400 200h-80" +
            "q-17 0-28.5-11.5T560-440v-240q0-70 51.5-135T718-880q18 0 30 14t12 33v713q0 17-11.5 28.5T720-80" +
            "q-17 0-28.5-11.5T680-120v-280Z",
        // local_cafe
        PlaceKind.Cafe to
            "M200-120q-17 0-28.5-11.5T160-160q0-17 11.5-28.5T200-200h560q17 0 28.5 11.5T800-160q0 17-11.5 28.5" +
            "T760-120H200Zm120-160q-66 0-113-47t-47-113v-320q0-33 23.5-56.5T240-840h560q33 0 56.5 23.5T880-760v120" +
            "q0 33-23.5 56.5T800-560h-80v120q0 66-47 113t-113 47H320Zm400-360h80v-120h-80v120Z",
        // local_bar
        PlaceKind.Bar to
            "M440-200v-200L138-740q-8-8-13-18.5t-5-21.5q0-26 18-43t44-17h596q26 0 44 17t18 43q0 11-5 21.5T822-740" +
            "L520-400v200h160q17 0 28.5 11.5T720-160q0 17-11.5 28.5T680-120H280q-17 0-28.5-11.5T240-160" +
            "q0-17 11.5-28.5T280-200h160ZM298-680h364l72-80H226l72 80Z",
        // bakery_dining
        PlaceKind.Bakery to
            "m835-252-99-34 78-215 85 175q14 27-12 55t-52 19Zm-251-38 43-374q2-15 13.5-20.5t27.5-.5l100 37" +
            "q14 6 18.5 18t-.5 26L673-290h-89Zm-296 0L175-604q-5-14-.5-26.5T193-648l100-37q14-6 26.5-.5T334-664" +
            "l42 374h-88Zm-172 38q-26 8-47-19.5T62-326l86-175 77 215-109 34Zm320-38-48-430q-2-17 9.5-28.5T426-760h108" +
            "q17 0 28.5 11.5T572-720l-48 430h-88Z",
        // shopping_cart
        PlaceKind.Supermarket to
            "M280-80q-33 0-56.5-23.5T200-160q0-33 23.5-56.5T280-240q33 0 56.5 23.5T360-160q0 33-23.5 56.5T280-80Z" +
            "m400 0q-33 0-56.5-23.5T600-160q0-33 23.5-56.5T680-240q33 0 56.5 23.5T760-160q0 33-23.5 56.5T680-80Z" +
            "M208-800h590q23 0 35 20.5t1 41.5L692-482q-11 20-29.5 31T622-440H324l-44 80h440q17 0 28.5 11.5T760-320" +
            "q0 17-11.5 28.5T720-280H280q-45 0-68-39.5t-2-78.5l54-98-144-304H80q-17 0-28.5-11.5T40-840q0-17 11.5-28.5" +
            "T80-880h65q11 0 21 6t15 17l27 57Z",
        // hotel
        PlaceKind.Hotel to
            "M80-200q-17 0-28.5-11.5T40-240v-520q0-17 11.5-28.5T80-800q17 0 28.5 11.5T120-760v360h320v-240" +
            "q0-33 23.5-56.5T520-720h240q66 0 113 47t47 113v320q0 17-11.5 28.5T880-200q-17 0-28.5-11.5T840-240v-80" +
            "H120v80q0 17-11.5 28.5T80-200Zm200-240q-50 0-85-35t-35-85q0-50 35-85t85-35q50 0 85 35t35 85q0 50-35 85" +
            "t-85 35Z",
        // local_pharmacy
        PlaceKind.Pharmacy to
            "M204-120q-42 0-65.5-33T128-225l72-215-72-215q-13-39 10.5-72t65.5-33h424l41-113q7-20 25.5-28.5" +
            "T733-903q20 7 28.5 25.5T763-839l-29 79h22q42 0 65.5 33t10.5 72l-72 215 72 215q13 39-10.5 72T756-120H204Z" +
            "m236-160h80v-120h120v-80H520v-120h-80v120H320v80h120v120Zm-236 80h552l-80-240 80-240H204l80 240-80 240Z" +
            "m0 0 80-240-80-240h552l-80 240 80 240H204Z",
        // local_gas_station
        PlaceKind.Fuel to
            "M160-160v-600q0-33 23.5-56.5T240-840h240q33 0 56.5 23.5T560-760v280h40q33 0 56.5 23.5T680-400v180" +
            "q0 17 11.5 28.5T720-180q17 0 28.5-11.5T760-220v-288q-9 5-19 6.5t-21 1.5q-42 0-71-29t-29-71" +
            "q0-32 17.5-57.5T684-694l-63-63q-9-9-9-21t9-21q8-8 20.5-8.5T663-800l127 124q15 15 22.5 35t7.5 41v380" +
            "q0 42-29 71t-71 29q-42 0-71-29t-29-71v-200h-60v260q0 17-11.5 28.5T520-120H200q-17 0-28.5-11.5T160-160Z" +
            "m80-400h240v-200H240v200Zm480 0q17 0 28.5-11.5T760-600q0-17-11.5-28.5T720-640q-17 0-28.5 11.5T680-600" +
            "q0 17 11.5 28.5T720-560Z",
        // rv_hookup
        PlaceKind.CaravanSite to RV_HOOKUP_GLYPH,
        // camping
        PlaceKind.CampSite to CAMPING_FILLED_GLYPH,
        // local_parking
        PlaceKind.Parking to LOCAL_PARKING_GLYPH,
        // train
        PlaceKind.Transit to
            "M160-340v-380q0-53 27.5-84.5t72.5-48q45-16.5 102.5-22T480-880q66 0 124.5 5.5t102 22" +
            "q43.5 16.5 68.5 48t25 84.5v380q0 59-40.5 99.5T660-200l20 20q17 17 8 38.5T655-120q-7 0-13.5-2.5T630-130" +
            "l-70-70H400l-70 70q-5 5-11.5 7.5T305-120q-23 0-32.5-21.5T280-180l20-20q-59 0-99.5-40.5T160-340Zm80-220" +
            "h200v-120H240v120Zm280 0h200v-120H520v120ZM340-320q26 0 43-17t17-43q0-26-17-43t-43-17q-26 0-43 17t-17 43" +
            "q0 26 17 43t43 17Zm280 0q26 0 43-17t17-43q0-26-17-43t-43-17q-26 0-43 17t-17 43q0 26 17 43t43 17Z",
        // account_balance
        PlaceKind.Culture to
            "M200-320v-200q0-17 11.5-28.5T240-560q17 0 28.5 11.5T280-520v200q0 17-11.5 28.5T240-280" +
            "q-17 0-28.5-11.5T200-320Zm240 0v-200q0-17 11.5-28.5T480-560q17 0 28.5 11.5T520-520v200q0 17-11.5 28.5" +
            "T480-280q-17 0-28.5-11.5T440-320ZM120-120q-17 0-28.5-11.5T80-160q0-17 11.5-28.5T120-200h720" +
            "q17 0 28.5 11.5T880-160q0 17-11.5 28.5T840-120H120Zm560-200v-200q0-17 11.5-28.5T720-560q17 0 28.5 11.5" +
            "T760-520v200q0 17-11.5 28.5T720-280q-17 0-28.5-11.5T680-320Zm160-320H116q-15 0-25.5-10.5T80-676v-22" +
            "q0-11 5.5-19t14.5-13l344-172q17-8 36-8t36 8l342 171q11 5 16.5 15t5.5 21v15q0 17-11.5 28.5T840-640Z",
        // school
        PlaceKind.Education to
            "M840-320v-236L518-381q-18 10-38 10t-38-10L104-565q-11-6-15.5-15T84-600q0-11 4.5-20t15.5-15l338-184" +
            "q9-5 18.5-7.5T480-829q10 0 19.5 2.5T518-819l381 208q10 5 15.5 14.5T920-576v256q0 17-11.5 28.5T880-280" +
            "q-17 0-28.5-11.5T840-320ZM442-141 242-249q-20-11-31-30t-11-41v-152l242 131q18 10 38 10t38-10l242-131v152" +
            "q0 22-11 41t-31 30L518-141q-9 5-18.5 7.5T480-131q-10 0-19.5-2.5T442-141Z",
        // shopping_bag
        PlaceKind.Shop to
            "M240-80q-33 0-56.5-23.5T160-160v-480q0-33 23.5-56.5T240-720h80q0-66 47-113t113-47q66 0 113 47t47 113" +
            "h80q33 0 56.5 23.5T800-640v480q0 33-23.5 56.5T720-80H240Zm160-640h160q0-33-23.5-56.5T480-800" +
            "q-33 0-56.5 23.5T400-720Zm200 200q17 0 28.5-11.5T640-560v-80h-80v80q0 17 11.5 28.5T600-520Zm-240 0" +
            "q17 0 28.5-11.5T400-560v-80h-80v80q0 17 11.5 28.5T360-520Z",
        // landscape
        PlaceKind.Nature to
            "m88-304 160-213q6-8 14.5-12t17.5-4q9 0 17.5 4t14.5 12l136 181q6 8 14 12t18 4q25 0 36-22.5t-4-42.5" +
            "l-84-111q-8-11-8-24t8-24l100-133q6-8 14.5-12t17.5-4q9 0 17.5 4t14.5 12l280 373q15 20 4 42t-36 22H120" +
            "q-25 0-36-22t4-42Z",
        // location_city
        PlaceKind.Area to
            "M120-200v-400q0-33 23.5-56.5T200-680h160v-47q0-16 6-30.5t17-25.5l40-40q23-23 57-23t57 23l40 40" +
            "q11 11 17 25.5t6 30.5v207h160q33 0 56.5 23.5T840-440v240q0 33-23.5 56.5T760-120H200q-33 0-56.5-23.5" +
            "T120-200Zm80 0h80v-80h-80v80Zm0-160h80v-80h-80v80Zm0-160h80v-80h-80v80Zm240 320h80v-80h-80v80Zm0-160h80" +
            "v-80h-80v80Zm0-160h80v-80h-80v80Zm0-160h80v-80h-80v80Zm240 480h80v-80h-80v80Zm0-160h80v-80h-80v80Z",
        // signpost
        PlaceKind.Street to
            "M440-120v-120H273q-16 0-30.5-6T217-263l-69-69q-12-12-12-28t12-28l69-69q11-11 25.5-17t30.5-6h167v-80" +
            "H200q-17 0-28.5-11.5T160-600v-160q0-17 11.5-28.5T200-800h240v-40q0-17 11.5-28.5T480-880q17 0 28.5 11.5" +
            "T520-840v40h167q16 0 30.5 6t25.5 17l69 69q12 12 12 28t-12 28l-69 69q-11 11-25.5 17t-30.5 6H520v80h240" +
            "q17 0 28.5 11.5T800-440v160q0 17-11.5 28.5T760-240H520v120q0 17-11.5 28.5T480-80q-17 0-28.5-11.5T440-120" +
            "Z",
        // my_location
        PlaceKind.Point to
            "M440-82v-40q-125-14-214.5-103.5T122-440H82q-17 0-28.5-11.5T42-480q0-17 11.5-28.5T82-520h40" +
            "q14-125 103.5-214.5T440-838v-40q0-17 11.5-28.5T480-918q17 0 28.5 11.5T520-878v40q125 14 214.5 103.5" +
            "T838-520h40q17 0 28.5 11.5T918-480q0 17-11.5 28.5T878-440h-40q-14 125-103.5 214.5T520-122v40" +
            "q0 17-11.5 28.5T480-42q-17 0-28.5-11.5T440-82Zm40-118q116 0 198-82t82-198q0-116-82-198t-198-82" +
            "q-116 0-198 82t-82 198q0 116 82 198t198 82Zm0-120q-66 0-113-47t-47-113q0-66 47-113t113-47q66 0 113 47" +
            "t47 113q0 66-47 113t-113 47Z",
        // event
        PlaceKind.Event to
            "M580-240q-42 0-71-29t-29-71q0-42 29-71t71-29q42 0 71 29t29 71q0 42-29 71t-71 29ZM200-80q-33 0-56.5-23.5T120-160v-560" +
            "q0-33 23.5-56.5T200-800h40v-40q0-17 11.5-28.5T280-880q17 0 28.5 11.5T320-840v40h320v-40q0-17 11.5-28.5" +
            "T680-880q17 0 28.5 11.5T720-840v40h40q33 0 56.5 23.5T840-720v560q0 33-23.5 56.5T760-80H200Zm0-80h560v-400" +
            "H200v400Z",
    )

/** Material Symbols are drawn on a 960 grid whose y runs from -960 to 0. */
private const val GRID = 960f

/** A white dot: the glyph of a place of no particular kind on its pin. */
private const val DOT = "M480-640a160 160 0 1 0 0 320a160 160 0 1 0 0-320z"

/** Each kind's icon, made when it is first drawn: the search page's first frame parses its eight tiles' paths, not every kind's. */
private val kindIcons: Map<PlaceKind, Lazy<ImageVector>> =
    PlaceKind.entries.associateWith { kind ->
        lazy {
            val glyph = KIND_GLYPHS[kind]
            if (glyph == null) {
                AppIcons.Place
            } else {
                ImageVector
                    .Builder(name = "Kind$kind", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = GRID, viewportHeight = GRID)
                    .addGroup(translationY = GRID)
                    .addPath(PathParser().parsePathString(glyph).toNodes(), fill = SolidColor(Color.Black))
                    .clearGroup()
                    .build()
            }
        }
    }

/** The icon of [kind] for lists and tiles (tinted by them). */
val PlaceKind.icon: ImageVector get() = kindIcons.getValue(this).value

/** The pin's outline: a round head over a point at the bottom middle, 24 x 30 units. */
private const val PIN =
    "M12 1C6.48 1 2 5.48 2 11c0 6.6 8.1 15.9 9.3 17.3c.38.44 1.02.44 1.4 0C13.9 26.9 22 17.6 22 11C22 5.48 17.52 1 12 1z"

/** Height of a pin's viewport; its tip is at the bottom, so the pin is drawn above its point. */
internal const val PIN_VIEWPORT_HEIGHT = 30f

/** The white glyph of [kind], [share] of 24 units wide, its middle at ([centreX], [centreY]) of a 24-unit-wide viewport. */
private fun ImageVector.Builder.addGlyph(
    kind: PlaceKind,
    share: Float,
    centreX: Float,
    centreY: Float,
): ImageVector.Builder {
    val scale = glyphShare(kind, share) * 24f / GRID
    return addGroup(
        scaleX = scale,
        scaleY = scale,
        translationX = centreX - GRID / 2 * scale,
        translationY = centreY + GRID / 2 * scale,
    ).addPath(PathParser().parsePathString(KIND_GLYPHS_FILLED[kind] ?: DOT).toNodes(), fill = SolidColor(Color.White))
        .clearGroup()
}

/**
 * The croissant glyph is wide and shallow (~520 of 960 units tall), so scaling it up slightly
 * keeps its segments legible on 18 dp badges and 24 x 30 dp pins while staying inside the outline.
 */
private fun glyphShare(
    kind: PlaceKind,
    baseShare: Float,
): Float = if (kind == PlaceKind.Bakery) baseShare * BAKERY_GLYPH_MULTIPLIER else baseShare

private const val BAKERY_GLYPH_MULTIPLIER = 1.18f

/**
 * The map pin of [kind]: [fill] with a white outline and the kind's white glyph in its head. The tip
 * sits at the bottom middle, so the pin stands on its point and leaves the point's own map label
 * readable beside it.
 */
fun pinIcon(
    kind: PlaceKind,
    fill: Color,
): ImageVector =
    ImageVector
        .Builder(
            name = "Pin$kind",
            defaultWidth = 24.dp,
            defaultHeight = 30.dp,
            viewportWidth = 24f,
            viewportHeight = PIN_VIEWPORT_HEIGHT,
        ).addPath(
            PathParser().parsePathString(PIN).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.5f,
        ).addGlyph(kind, GLYPH_SHARE, centreX = 12f, centreY = 11f)
        .build()

/** The glyph fills about half the pin's head. */
private const val GLYPH_SHARE = 0.5f

/**
 * Smaller, plainer search pin for Overture Maps places: [fill] with a white outline and a plain
 * white dot instead of a category glyph, drawn under OpenStreetMap results.
 */
fun overturePinIcon(fill: Color): ImageVector =
    ImageVector
        .Builder(
            name = "OverturePin",
            defaultWidth = 18.dp,
            defaultHeight = 22.dp,
            viewportWidth = 24f,
            viewportHeight = PIN_VIEWPORT_HEIGHT,
        ).addPath(
            PathParser().parsePathString(PIN).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.5f,
        ).addGlyph(PlaceKind.Other, GLYPH_SHARE, centreX = 12f, centreY = 11f)
        .build()

/** A round badge's outline: a circle filling its 24 x 24 units. */
private const val BADGE = "M12 1a11 11 0 1 0 0 22a11 11 0 1 0 0-22z"

/** The glyph fills a bit more than half of a badge. */
private const val BADGE_GLYPH_SHARE = 0.58f

/**
 * The round map badge of [kind]: [fill] with a white outline and the kind's white glyph (a dot for a
 * place of no particular kind), centred on its point.
 */
fun badgeIcon(
    kind: PlaceKind,
    fill: Color,
    size: Dp = 24.dp,
): ImageVector =
    ImageVector
        .Builder(name = "Badge$kind", defaultWidth = size, defaultHeight = size, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(BADGE).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
        ).addGlyph(kind, BADGE_GLYPH_SHARE, centreX = 12f, centreY = 12f)
        .build()

/** A round map badge's ring to hold another icon: [fill] inside a [ring] outline, the size of [badgeIcon]. */
internal fun ringIcon(
    fill: Color,
    ring: Color,
): ImageVector =
    ImageVector
        .Builder(name = "Ring", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(BADGE).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(ring),
            strokeLineWidth = 2f,
        ).build()
