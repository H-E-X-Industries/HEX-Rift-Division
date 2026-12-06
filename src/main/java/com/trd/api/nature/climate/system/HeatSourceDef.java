package com.trd.api.nature.climate.system;

import com.trd.api.nature.climate.ModHeatSources;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * Описание источника тепла (или холода) для климатической системы.
 * <p>
 * <b>Единственный источник правды</b> о числах источника. Все значения
 * задаются в {@link ModHeatSources} через {@link #builder(String)}.
 *
 * <h2>Три независимые оси</h2>
 * <ul>
 *   <li>{@link Role} — <b>роль</b>: {@code HEATER} греет, {@code COOLER} охлаждает;</li>
 *   <li>{@link Kind} — <b>тип</b>: {@code ACTIVE} — прибор (печь, радиатор, бойлер) со своей
 *       температурой/топливом, {@code PASSIVE} — природный блок (лава, лёд, магма);</li>
 *   <li>{@code physical} — <b>состояние</b> (только у {@code PASSIVE}, живёт в
 *       {@link com.trd.api.nature.climate.system.room.ThermalStateStore}): нефизичный источник имеет запас 1
 *       и его запас не тратится; физичный — оказался в герметичном помещении и тратит запас.</li>
 * </ul>
 * Внимание: «физичный» ≠ «активный». Активный — это прибор; физичный — пассивный блок в комнате.
 *
 * <h2>Теплопроводность — главная характеристика</h2>
 * {@code conductivity} (0..1) — честная доля температуры источника, доходящая до воздуха.
 * Из неё выводятся остальные числа (задавать их вручную больше нельзя):
 * <pre>
 *   outputHeat   = surfaceTemp × min(k, 0.9)            // HEATER (кап 90% температуры)
 *   coolingPower = (15 − surfaceTemp) × k               // COOLER
 *   radius       = clamp(20 × k, 1, 20)                 // PASSIVE: 10% k → 2 блока
 *   radius       = clamp(outputHeat × 0.3 + 2, 3.5, 9)  // ACTIVE: прибор с корпусом
 * </pre>
 * Пример: температура 100 °C и проводимость 10% дают 10 °C отдачи и радиус ~2 блока.
 * <p>
 * У активных приборов ({@code dynamicConductivity}) проводимость разгоняется со временем
 * работы: {@code k_eff = k × ramp(время)}, разгон 0→100% за {@code warmupTicks}
 * (см. {@link ActiveWorkingTracker}). Печь не греет соседей в первую секунду —
 * она постепенно выходит на режим.
 *
 * <h2>Запас и истощение (только PASSIVE)</h2>
 * У пассивного источника есть <b>запас</b> {@code reserve} (0..1), хранящийся в состоянии мира.
 * {@code reserve == 1} — источник «свежий»; по мере работы он падает, и запас <b>и есть</b>
 * коэффициент эффективности: им умножаются выход тепла, радиус, мощность и потолок комнаты.
 * <p>
 * Температура нагревателя выводится из запаса:
 * {@code T = phaseTemp + reserve × (surfaceTemp − phaseTemp)}.
 * По истощении источник превращается в {@code depletedBlock} (цепочки:
 * лава → магма → базальт; синий лёд → плотный лёд → лёд → вода) либо, если задан
 * {@code depletesToUnlit}, просто гаснет ({@code LIT=false}) — так тухнут костры.
 * Текучая лава запаса не имеет и из системы истощения исключена: её блоки отступают
 * сами по ванильной механике после застывания источника-родителя.
 * <p>
 * Расход запаса:
 * <ul>
 *   <li>{@code HEATER} — {@code drainRate × работа} в секунду, где работа —
 *       нормированный дисбаланс температур с комнатой;</li>
 *   <li>{@code COOLER} — чем горячее среда, тем быстрее таяние:
 *       {@code доля = clamp((T_комнаты − T_источника) / (500 − T_источника), 0, 1)},
 *       расход {@code доля × 50%} запаса в секунду (при 500 °C — половина запаса).</li>
 * </ul>
 *
 * <h2>Как считается тепло</h2>
 * <pre>
 *   ΔT(у поверхности) = sourceTemp × conductivity × запас    // HEATER (outputHeat — потолок)
 *   ΔT(у поверхности) = coolingPower × запас                 // COOLER
 *   ΔT(в точке)       = ΔT(у поверхности) × спад(расстояние)
 *   спад(d)           = (1 − d/R)^p × (1 + p·d/R),  p — от spread
 *   R                 = radius × мощность × spread
 * </pre>
 * Форма спада задаётся отдельным полем {@code spread}: 1 — тепло уходит далеко
 * и равномерно, 0 — держится у поверхности.
 */
public record HeatSourceDef(
        String id,
        Role role,
        Kind kind,
        /** Базовая (паспортная) температура источника, °C. */
        float surfaceTemp,
        /** HEATER: потолок отдачи у поверхности, °C. Вычисляется из conductivity. */
        float outputHeat,
        /** COOLER: сколько °C источник способен забрать. Вычисляется из conductivity. */
        float coolingPower,
        /** Радиус излучения. Вычисляется из conductivity (PASSIVE) или outputHeat (ACTIVE). */
        float radius,
        /**
         * Теплопроводность 0..1 — <b>главная характеристика</b> источника: доля
         * паспортной температуры, доходящая до воздуха. Из неё выводятся
         * {@code outputHeat}/{@code coolingPower} и {@code radius}.
         */
        float conductivity,
        /**
         * Форма спада и радиус 0..1. 1 — тепло уходит далеко и равномерно,
         * 0 — держится у поверхности. В паспорте не показывается.
         */
        float spread,
        /** Костёр и факел физически не греют большую пещеру. */
        boolean negligibleInLargeRooms,
        /** Нижняя граница шкалы прибора (для PASSIVE не используется). */
        float deviceScaleMin,
        /** Верхняя граница шкалы прибора; {@code <= min} → шкалы нет, активность из состояния. */
        float deviceScaleMax,
        /** Порог истощения: лава → 300 °C (магма), лёд → 0 °C (вода). */
        float phaseTemp,
        /** HEATER: доля запаса, теряемая в секунду при полном дисбалансе с комнатой. */
        float drainRate,
        /** Доля запаса, восстанавливаемая в секунду при сильном перепаде. */
        float restoreRate,
        /** Во сколько раз среда должна «превысить» источник, чтобы началось восстановление. */
        float restoreFactor,
        /** Абсолютный порог восстановления для охладителя с surfaceTemp == 0 (обычный лёд). */
        float restoreBelow,
        /** Во что превращается источник при истощении (магма, базальт, вода, ...). */
        ResourceLocation depletedBlock,
        /**
         * При истощении блок не заменяется, а гаснет ({@code LIT=false}) — костры.
         * Игнорируется, если у блока нет свойства {@code LIT}.
         */
        boolean depletesToUnlit,
        /**
         * Фоновый источник (текучая лава): излучает напрямую, но не замеряется
         * термометром и не влияет на температуру герметичных комнат.
         */
        boolean background,
        /**
         * Множитель прямого излучения (игрок рядом с блоком). На температуру
         * герметичных комнат не влияет — там работает только {@code outputHeat}.
         */
        float directHeatBoost,
        /**
         * Динамическая теплопроводность (только ACTIVE): {@code k_eff = k × ramp(время работы)}.
         * Прибор выходит на полную отдачу постепенно, за {@code warmupTicks} тиков.
         */
        boolean dynamicConductivity,
        /** Длительность разгона динамической проводимости, тиков. */
        int warmupTicks
) {

    public enum Role { HEATER, COOLER }

    public enum Kind { ACTIVE, PASSIVE }

    /** Доля отдачи равна самой теплопроводности: 0% → 0 °C, 100% → вся температура. */
    public static final float MIN_TRANSFER = 0.0f;
    public static final float MAX_TRANSFER = 1.0f;
    /** Кап при выводе outputHeat: не более 90% температуры источника. */
    public static final float MAX_OUTPUT_FRACTION = 0.9f;
    /** Минимальная доля радиуса излучения при нулевой мощности. */
    public static final float MIN_RADIUS_FACTOR = 0.35f;
    /**
     * Множители радиуса от тепловыхода. При {@code outputHeat <= 100} радиус равен
     * заявленному (умноженному только на {@code spread} и мощность), удвоение
     * получают лишь реально мощные источники.
     */
    public static final float HEAT_RADIUS_MIN_SCALE = 1.0f;
    public static final float HEAT_RADIUS_MAX_SCALE = 2.0f;
    /** Показатель формы спада: 1 — плохой проводник, 3 — хороший. */
    public static final float FALLOFF_EXPONENT_MIN = 1.0f;
    public static final float FALLOFF_EXPONENT_MAX = 3.0f;
    /** Нейтральная температура воздуха, от которой считается coolingPower охладителей. */
    public static final float NEUTRAL_TEMP = 15.0f;
    /** PASSIVE: каждый 1% проводимости даёт 0.2 блока радиуса (100% → 20 блоков). */
    public static final float PASSIVE_RADIUS_PER_CONDUCTIVITY = 20.0f;
    public static final float MIN_RADIUS = 1.0f;
    /** Минимальный радиус природного источника: иначе слабый нагрев не достаёт даже до соседнего блока. */
    public static final float MIN_PASSIVE_RADIUS = 4.0f;
    public static final float MAX_RADIUS = 20.0f;
    /** Разгон активных приборов по умолчанию: 40 секунд до полной проводимости. */
    public static final int WARMUP_TICKS = 800;
    /** Шкала таяния охладителей: при этой температуре среды расход запаса максимален. */
    public static final float MAX_MELT_TEMP = 500.0f;
    /** Максимальная доля запаса, теряемая охладителем за секунду (при MAX_MELT_TEMP). */
    public static final float MAX_MELT_DRAIN = 0.5f;

    public HeatSourceDef {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("HeatSourceDef: id не может быть пустым");
        }
        if (role == null || kind == null) {
            throw new IllegalArgumentException("HeatSourceDef: role и kind обязательны");
        }
        outputHeat = Mth.clamp(outputHeat, 0.0f, 500.0f);
        coolingPower = Mth.clamp(coolingPower, 0.0f, 500.0f);
        radius = Mth.clamp(radius, 0.5f, MAX_RADIUS);
        conductivity = Mth.clamp(conductivity, 0.0f, 1.0f);
        spread = Mth.clamp(spread, 0.0f, 1.0f);
        drainRate = Math.max(0.0f, drainRate);
        restoreRate = Math.max(0.0f, restoreRate);
        restoreFactor = Math.max(1.0f, restoreFactor);
        restoreBelow = Math.abs(restoreBelow);
        directHeatBoost = Math.max(0.0f, directHeatBoost);
        warmupTicks = Math.max(1, warmupTicks);
    }

    public boolean isCooling() {
        return role == Role.COOLER;
    }

    public boolean isPassive() {
        return kind == Kind.PASSIVE;
    }

    /**
     * Тратит ли источник запас и способен ли истощиться. Источники без механики
     * истощения (текучая лава, огонь) в хранилище состояний не регистрируются
     * и всегда работают на полную мощность.
     */
    public boolean hasDepletion() {
        return drainRate > 0.0f || depletedBlock != null || depletesToUnlit;
    }

    /**
     * Доля собственной температуры, передаваемая окружению — честная доля
     * {@code conductivity}: {@code T × transferFactor} даёт реальный жар у поверхности.
     */
    public float transferFactor() {
        return MIN_TRANSFER + (MAX_TRANSFER - MIN_TRANSFER) * conductivity;
    }

    /**
     * Доля отдачи при <b>текущей</b> температуре источника.
     * Пассивные блоки и охладители используют фиксированную {@link #transferFactor()};
     * активные нагреватели — то же честное значение из теплопроводности.
     */
    public float transferFactor(float sourceTemp) {
        return transferFactor();
    }

    /**
     * Температура, которую источник сообщает внешнему миру (потолок излучения, термометр).
     * <p>
     * У приборов без температурной шкалы ({@code deviceScaleMax <= deviceScaleMin})
     * блок-сущность сообщает «1.0» как флаг включения, а не градусы — подставляем паспорт.
     */
    public float effectiveTemperature(float reportedTemp) {
        if (kind == Kind.ACTIVE && deviceScaleMax <= deviceScaleMin) {
            return surfaceTemp;
        }
        return reportedTemp;
    }

    /** Выход источника у поверхности, °C (полная эффективность). */
    public float radiantOutput(float sourceTemp) {
        return radiantOutput(sourceTemp, 1.0f);
    }

    /**
     * Выход источника с учётом эффективности (запаса, разгона проводимости) — °C.
     * <p>
     * Без этого множителя остывшая лава с запасом 20% всё равно выдавала бы
     * потолок {@code outputHeat}, пока её температура не упала бы ниже самого потолка.
     */
    public float radiantOutput(float sourceTemp, float efficiency) {
        float e = Mth.clamp(efficiency, 0.0f, 1.0f);
        if (isCooling()) {
            // coolingPower уже в °C: это ровно те градусы, которые источник забирает.
            // Теплопроводность здесь не множитель (она уже учтена в coolingPower).
            return coolingPower * e;
        }
        float temp = effectiveTemperature(sourceTemp);
        return Math.min(outputHeat, temp * transferFactor(temp)) * e;
    }

    /** Мощность прибора (0..1) при заданной температуре. */
    public float powerAt(float deviceTemp) {
        if (deviceScaleMax <= deviceScaleMin) {
            return deviceTemp >= deviceScaleMin ? 1.0f : 0.0f;
        }
        return Mth.clamp((deviceTemp - deviceScaleMin) / (deviceScaleMax - deviceScaleMin), 0.0f, 1.0f);
    }

    /** Эффективный радиус излучения при текущей мощности. */
    public float radiusAt(float power) {
        return radius * (MIN_RADIUS_FACTOR + (1.0f - MIN_RADIUS_FACTOR) * power);
    }

    /** Множитель радиуса от тепловыхода. */
    public float heatRadiusScale(float outputHeatValue) {
        return Mth.clamp(outputHeatValue / 100.0f, HEAT_RADIUS_MIN_SCALE, HEAT_RADIUS_MAX_SCALE);
    }

    /** Показатель формы спада температуры от расстояния (задаётся spread). */
    public float falloffExponent() {
        return FALLOFF_EXPONENT_MIN
                + (FALLOFF_EXPONENT_MAX - FALLOFF_EXPONENT_MIN) * (1.0f - spread);
    }

    /** Доля радиуса, доступная источнику из-за его формы излучения (spread). */
    public float spreadByConductivity() {
        return 0.6f + 0.4f * spread;
    }

    /**
     * Температура источника при заданном запасе (только для PASSIVE).
     * Нагреватель остывает вместе с запасом; охладитель остаётся на surfaceTemp.
     */
    public float temperatureAt(float reserve) {
        if (!isPassive() || isCooling()) {
            return surfaceTemp;
        }
        float span = surfaceTemp - phaseTemp;
        if (span <= 0.0f) {
            return surfaceTemp;
        }
        return phaseTemp + span * Mth.clamp(reserve, 0.0f, 1.0f);
    }

    /** Шкала полного дисбаланса с комнатой: делитель для скорости расхода запаса. */
    public float workSpan() {
        if (isCooling()) {
            return Math.max(1.0f, coolingPower);
        }
        return Math.max(1.0f, surfaceTemp - phaseTemp);
    }

    /**
     * Расход запаса охладителя за секунду при заданной температуре среды.
     * Чем горячее среда, тем быстрее таяние: от 0 при {@code roomTemp <= surfaceTemp}
     * до {@link #MAX_MELT_DRAIN} (50% запаса/сек) при {@link #MAX_MELT_TEMP} (500 °C).
     */
    public float meltDrainAt(float roomTemp) {
        float fraction = Mth.clamp(
                (roomTemp - surfaceTemp) / (MAX_MELT_TEMP - surfaceTemp), 0.0f, 1.0f);
        return fraction * MAX_MELT_DRAIN;
    }

    /** Создаёт builder с разумными значениями по умолчанию. */
    public static Builder builder(String id) {
        return new Builder(id);
    }

    /** Builder с именованными полями — вместо набора позиционных float. */
    public static final class Builder {
        private final String id;
        private Role role = Role.HEATER;
        private Kind kind = Kind.ACTIVE;
        private float surfaceTemp;
        private float conductivity = 0.5f;
        private float spread = 0.5f;
        private boolean negligibleInLargeRooms;
        private float deviceScaleMin = 1.0f;
        private float deviceScaleMax = 1.0f;
        private float phaseTemp;
        private float drainRate;
        private float restoreRate;
        private float restoreFactor = 2.0f;
        private float restoreBelow = 10.0f;
        private ResourceLocation depletedBlock;
        private boolean depletesToUnlit;
        private boolean background;
        private float directHeatBoost = 1.0f;
        private boolean dynamicConductivity;
        private int warmupTicks = WARMUP_TICKS;

        private Builder(String id) {
            this.id = id;
        }

        public Builder role(Role value) { this.role = value; return this; }
        public Builder kind(Kind value) { this.kind = value; return this; }
        public Builder heater() { return role(Role.HEATER); }
        public Builder cooler() { return role(Role.COOLER); }
        public Builder active() { return kind(Kind.ACTIVE); }
        public Builder passive() { return kind(Kind.PASSIVE); }
        public Builder surfaceTemp(float value) { this.surfaceTemp = value; return this; }
        /** Теплопроводность 0..1 — из неё выводятся отдача и радиус. */
        public Builder conductivity(float value) { this.conductivity = value; return this; }
        /** Форма спада/радиус. По умолчанию 0.5. */
        public Builder spread(float value) { this.spread = value; return this; }
        public Builder negligibleInLargeRooms(boolean value) { this.negligibleInLargeRooms = value; return this; }
        public Builder deviceScale(float min, float max) {
            this.deviceScaleMin = min;
            this.deviceScaleMax = max;
            return this;
        }
        public Builder phaseTemp(float value) { this.phaseTemp = value; return this; }
        public Builder drainRate(float value) { this.drainRate = value; return this; }
        public Builder restoreRate(float value) { this.restoreRate = value; return this; }
        public Builder restoreFactor(float value) { this.restoreFactor = value; return this; }
        public Builder restoreBelow(float value) { this.restoreBelow = value; return this; }
        public Builder depletedBlock(String value) {
            this.depletedBlock = value == null ? null : ResourceLocation.parse(value);
            return this;
        }
        /** При истощении гаснуть ({@code LIT=false}), а не заменяться другим блоком. */
        public Builder depletesToUnlit() { this.depletesToUnlit = true; return this; }
        /** Фоновый источник: греет только напрямую, без замеров и влияния на комнаты. */
        public Builder background() { this.background = true; return this; }
        /** Множитель прямого излучения (на комнаты не влияет). */
        public Builder directHeatBoost(float value) { this.directHeatBoost = value; return this; }
        /** Разгон проводимости по времени работы (ACTIVE). */
        public Builder dynamicConductivity() { this.dynamicConductivity = true; return this; }
        public Builder warmup(int ticks) { this.warmupTicks = ticks; return this; }

        public HeatSourceDef build() {
            if (kind == Kind.PASSIVE && role == Role.HEATER && phaseTemp >= surfaceTemp) {
                throw new IllegalArgumentException(
                        "PASSIVE HEATER " + id + ": phaseTemp должен быть ниже surfaceTemp");
            }
            // Теплопроводность — главная характеристика: отдача и радиус выводятся из неё.
            float k = Mth.clamp(conductivity, 0.0f, 1.0f);
            float outHeat = 0.0f;
            float coolPow = 0.0f;
            if (role == Role.HEATER) {
                outHeat = surfaceTemp * Math.min(k, MAX_OUTPUT_FRACTION);
            } else {
                coolPow = Math.max(0.0f, NEUTRAL_TEMP - surfaceTemp) * k;
            }
            float rad;
            if (kind == Kind.PASSIVE) {
                rad = Mth.clamp(k * PASSIVE_RADIUS_PER_CONDUCTIVITY, MIN_PASSIVE_RADIUS, MAX_RADIUS);
            } else {
                // Прибор с корпусом и принудительной конвекцией: радиус от мощности.
                rad = Mth.clamp(outHeat * 0.3f + 2.0f, 3.5f, 9.0f);
            }
            return new HeatSourceDef(id, role, kind, surfaceTemp, outHeat, coolPow,
                    rad, k, spread, negligibleInLargeRooms, deviceScaleMin, deviceScaleMax,
                    phaseTemp, drainRate, restoreRate, restoreFactor, restoreBelow,
                    depletedBlock, depletesToUnlit, background, directHeatBoost,
                    dynamicConductivity, warmupTicks);
        }
    }
}
